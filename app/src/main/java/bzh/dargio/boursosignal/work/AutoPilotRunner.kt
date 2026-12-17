package bzh.dargio.boursosignal.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import bzh.dargio.boursosignal.BoursoSignalApp
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.domain.signals.AutoCandidate
import bzh.dargio.boursosignal.domain.signals.AutoHolding
import bzh.dargio.boursosignal.domain.signals.AutoOrderKind
import bzh.dargio.boursosignal.domain.signals.AutoPilot
import bzh.dargio.boursosignal.domain.signals.AutoPilotConfig
import bzh.dargio.boursosignal.domain.signals.ExitAction
import bzh.dargio.boursosignal.domain.signals.Regime
import bzh.dargio.boursosignal.domain.signals.Stance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Pilote automatique du portefeuille TEST : applique lui-même les conseils (achat,
 * allègement, vente) au lieu de les notifier. Ne touche JAMAIS au portefeuille réel.
 * Chaque ordre est noté dans le journal (« Pilote auto : … ») et notifié.
 */
object AutoPilotRunner {

    const val REASON_PREFIX = "Pilote auto"
    private const val FRESH_SCAN_MS = 75 * 60 * 1000L
    private val lock = Mutex()

    fun config(container: AppContainer): AutoPilotConfig {
        val s = container.settings
        return AutoPilotConfig(
            buyEnabled = s.autoBuyEnabled,
            sellEnabled = s.autoSellEnabled,
            maxPositions = s.autoMaxPositions,
            maxBuysPerDay = s.autoMaxBuysPerDay,
            cashReservePct = s.autoCashReservePct.toDouble(),
            cooldownDays = s.autoCooldownDays,
        )
    }

    /** Les idées du scanner sont-elles trop anciennes pour acheter (pilote actif, en séance) ? */
    suspend fun needsFreshScan(container: AppContainer, now: LocalDateTime): Boolean {
        val s = container.settings
        if (!s.autoPilotEnabled || !s.autoBuyEnabled || !AutoPilot.canTrade(now)) return false
        if (!container.paperRepository.isEnabled()) return false
        return System.currentTimeMillis() - container.marketScannerService.lastScanAt > FRESH_SCAN_MS
    }

    /** Un passage du pilote. Renvoie le nombre d'ordres fictifs exécutés. */
    suspend fun run(
        context: Context,
        container: AppContainer,
        now: LocalDateTime = LocalDateTime.now(ZoneId.of("Europe/Paris")),
    ): Int = lock.withLock {
        val s = container.settings
        val paper = container.paperRepository
        if (!s.autoPilotEnabled || !AutoPilot.canTrade(now) || !paper.isEnabled()) return@withLock 0
        val account = paper.observeAccount().first() ?: return@withLock 0
        val cfg = config(container)
        val strategy = container.strategyRepository.activeConfig()
        val regime = container.marketScannerService.regimeFromCache()?.regime
        val today = now.toLocalDate()

        // 1. Positions test et conseil de sortie (même calcul que les alertes manuelles).
        val holdings = mutableListOf<AutoHolding>()
        var positionsValue = 0.0
        for (p in paper.observePositions().first()) {
            val candles = container.marketRepository.refresh(p.ticker).getOrNull()
                ?: container.marketRepository.cachedCandles(p.ticker)
            val price = candles.lastOrNull()?.close ?: p.avgPrice
            positionsValue += p.quantity * price
            if (candles.isEmpty()) continue
            val advice = PositionAlerts.adviceFor(container, p.ticker, p.avgPrice, candles, strategy, regime, p.openedDate, "test")
            val key = "test:${p.ticker}"
            if (advice.action == ExitAction.HOLD) s.setLastExitNotified(key, null)
            holdings += AutoHolding(
                ticker = p.ticker, quantity = p.quantity, price = price, action = advice.action,
                reason = advice.reasons.firstOrNull() ?: "Conditions de sortie réunies",
                alreadyTrimmed = s.lastExitNotified(key) == "TRIM",
                sector = container.marketScannerService.sectorOf(p.ticker),
            )
        }
        val equity = account.cash + positionsValue

        // 2. Idées d'achat : seulement si le scan est récent et que le marché n'est pas en repli.
        val scanner = container.marketScannerService
        val fresh = System.currentTimeMillis() - scanner.lastScanAt <= FRESH_SCAN_MS
        val candidates = if (!cfg.buyEnabled || !fresh || regime == Regime.RISK_OFF) emptyList() else {
            scanner.opportunities.value
                .filter { it.stance == Stance.BUY && it.date == today.toString() }
                .filter { !s.peaOnly || scanner.isPea(it.ticker) != false }
                .sortedByDescending { it.score }
                .take(cfg.maxBuysPerDay * 3)
                .mapNotNull { o ->
                    // Cours le plus récent possible au moment de l'ordre.
                    val price = container.marketRepository.refresh(o.ticker).getOrNull()?.lastOrNull()?.close ?: o.price
                    AutoCandidate(o.ticker, price, o.score, o.reasons.firstOrNull() ?: "Idée d'achat du jour", o.plan, o.sector)
                }
        }

        // 3. Historique : délai de rachat et nombre d'achats automatiques du jour.
        val trades = paper.observeTrades().first()
        val lastSales = trades.filter { it.type == "SELL" }
            .mapNotNull { t -> runCatching { t.ticker to LocalDate.parse(t.date) }.getOrNull() }
            .groupBy({ it.first }, { it.second }).mapValues { (_, d) -> d.max() }
        val buysToday = trades.count { it.type == "BUY" && it.date == today.toString() && it.reason.startsWith(REASON_PREFIX) }

        val orders = AutoPilot.decide(
            now, cfg, strategy, account.cash, equity, holdings, candidates, lastSales, buysToday, s.activeFeeProfile(),
        )

        // 4. Exécution sur le portefeuille test, puis notification de chaque ordre passé.
        var done = 0
        for (o in orders) {
            val name = PositionAlerts.displayName(container, o.ticker)
            val qty = when (o.kind) {
                AutoOrderKind.SELL -> paper.sellAll(o.ticker, o.price, "$REASON_PREFIX : vente · ${o.reason}").also {
                    if (it > 0) { s.setLastExitNotified("test:${o.ticker}", null); Notifications.cancelExit(context, o.ticker, true) }
                }
                AutoOrderKind.TRIM -> paper.sellShares(o.ticker, o.price, o.quantity ?: 0, "$REASON_PREFIX : allègement · ${o.reason}").also {
                    if (it > 0) s.setLastExitNotified("test:${o.ticker}", "TRIM")
                }
                AutoOrderKind.BUY -> paper.buyShares(o.ticker, o.price, o.quantity ?: 0, "$REASON_PREFIX : achat · ${o.reason}")
            }
            if (qty <= 0) continue
            done++
            val kind = when (o.kind) { AutoOrderKind.BUY -> "AUTO_BUY"; AutoOrderKind.TRIM -> "AUTO_TRIM"; AutoOrderKind.SELL -> "AUTO_SELL" }
            Notifications.notifyAuto(context, o.ticker, name, kind, qty, o.price, o.reason, silent = !s.notificationsEnabled)
        }
        done
    }
}

/** Passage complet du pilote (scan des idées puis ordres), lancé quand les idées sont trop anciennes. */
class AutoPilotWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as BoursoSignalApp).container
        val now = LocalDateTime.now(ZoneId.of("Europe/Paris"))
        if (!AutoPilotRunner.needsFreshScan(container, now)) return Result.success()
        return try {
            container.marketScannerService.scan()
            AutoPilotRunner.run(applicationContext, container)
            Result.success()
        } catch (t: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "boursosignal_autopilot"

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<AutoPilotWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
        }
    }
}
