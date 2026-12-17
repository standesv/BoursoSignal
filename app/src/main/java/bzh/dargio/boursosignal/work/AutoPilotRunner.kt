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
import bzh.dargio.boursosignal.data.local.PaperTradeEntity
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.domain.signals.AutoCandidate
import bzh.dargio.boursosignal.domain.signals.AutoHolding
import bzh.dargio.boursosignal.domain.signals.AutoOrderKind
import bzh.dargio.boursosignal.domain.signals.AutoPilot
import bzh.dargio.boursosignal.domain.signals.AutoPilotConfig
import bzh.dargio.boursosignal.domain.signals.ExitAction
import bzh.dargio.boursosignal.domain.signals.LedgerTrade
import bzh.dargio.boursosignal.domain.signals.MarketClock
import bzh.dargio.boursosignal.domain.signals.TradeLedger
import bzh.dargio.boursosignal.domain.signals.Regime
import bzh.dargio.boursosignal.domain.signals.Stance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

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

        // 4. Exécution sur le portefeuille test, puis notification de chaque ordre passé,
        //    avec le détail chiffré (montant, frais, résultat, liquidités restantes).
        val fee = s.activeFeeProfile()
        val before = paper.observePositions().first().associateBy { it.ticker }
        var done = 0
        for (o in orders) {
            val name = PositionAlerts.displayName(container, o.ticker)
            val held = before[o.ticker]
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
            val cashAfter = paper.observeAccount().first()?.cash
            val gross = qty * o.price
            val f = fee.feeFor(gross)
            val body = buildString {
                if (o.kind == AutoOrderKind.BUY) {
                    append("Achat de $qty action(s) à ${eur(o.price)}, soit ${eur(gross + f)} frais compris (${eur(f)}).")
                } else {
                    val avg = held?.avgPrice
                    append("Vente de $qty action(s) à ${eur(o.price)}")
                    if (avg != null && avg > 0) {
                        val net = gross - f - qty * avg
                        append(" (PRU ${eur(avg)}). Résultat : ${eurSigned(net)} (${pctSigned(net / (qty * avg) * 100)}), frais de vente déduits.")
                    } else append(".")
                    if (o.kind == AutoOrderKind.TRIM && held != null) {
                        append(" Il reste ${"%.0f".format(held.quantity - qty)} action(s).")
                    }
                }
                append(" Raison : ${o.reason}.")
                if (cashAfter != null) append(" Liquidités test : ${eur(cashAfter)}.")
            }
            Notifications.notifyAuto(context, o.ticker, name, kind, qty, body, silent = !s.autoNotifyOrders)
        }
        done
    }

    /**
     * Bilan du soir : après la clôture, un jour de Bourse où le pilote a passé au moins
     * un ordre, une notification résume la journée (une seule par jour).
     */
    suspend fun maybeRecap(context: Context, container: AppContainer, now: LocalDateTime) {
        val s = container.settings
        if (!s.autoPilotEnabled || !s.autoRecapEnabled) return
        val day = now.toLocalDate()
        if (day.dayOfWeek.value >= 6 || now.toLocalTime().isBefore(MarketClock.CLOSE)) return
        if (s.autoRecapDate == day.toString()) return
        val paper = container.paperRepository
        if (!paper.isEnabled()) return
        val trades = paper.observeTrades().first()
        val todays = trades.filter { it.date == day.toString() && it.reason.startsWith(REASON_PREFIX) }
        s.autoRecapDate = day.toString()
        if (todays.isEmpty()) return

        val ledger = TradeLedger.replay(
            trades.sortedWith(compareBy<PaperTradeEntity>({ it.createdAt }, { it.id }))
                .map { LedgerTrade(it.id, it.ticker, it.type == "BUY", it.quantity, it.price, it.fees) },
            feesInPru = false,
        )
        val realized = todays.filter { it.type == "SELL" }.sumOf { ledger[it.id]?.netResult ?: 0.0 }
        val buys = todays.count { it.type == "BUY" }
        val trims = todays.count { it.type == "SELL" && it.reason.startsWith("$REASON_PREFIX : allègement") }
        val sells = todays.count { it.type == "SELL" } - trims
        val parts = buildList {
            if (buys > 0) add("$buys achat(s)")
            if (trims > 0) add("$trims allègement(s)")
            if (sells > 0) add("$sells vente(s)")
        }
        val snapshot = PortfolioSnapshots.test(container)
        val body = buildString {
            append(parts.joinToString(", ").replaceFirstChar { it.uppercase() }).append(".")
            if (trims + sells > 0) append(" Résultat réalisé : ${eurSigned(realized)}, tous frais inclus.")
            if (snapshot != null) {
                append(" Portefeuille test : ${eur(snapshot.total)}")
                val start = snapshot.initialCapital
                if (start != null && start > 0) append(" (${pctSigned((snapshot.total - start) / start * 100)} depuis le départ)")
                append(".")
            }
            append(" Appuie pour voir le journal.")
        }
        Notifications.notifyAutoRecap(context, "Test · Pilote auto : bilan du jour", body, silent = !s.autoNotifyOrders)
    }

    private fun eur(v: Double) = String.format(Locale.FRANCE, "%.2f €", v)
    private fun eurSigned(v: Double) = String.format(Locale.FRANCE, "%+.2f €", v)
    private fun pctSigned(v: Double) = String.format(Locale.FRANCE, "%+.1f %%", v)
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
