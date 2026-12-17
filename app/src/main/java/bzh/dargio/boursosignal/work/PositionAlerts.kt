package bzh.dargio.boursosignal.work

import android.content.Context
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.domain.signals.Candle
import bzh.dargio.boursosignal.domain.signals.EarningsGuard
import bzh.dargio.boursosignal.domain.signals.ExitAction
import bzh.dargio.boursosignal.domain.signals.ExitAdvice
import bzh.dargio.boursosignal.domain.signals.ExitAdvisor
import bzh.dargio.boursosignal.domain.signals.MarketRegimeEvaluator
import bzh.dargio.boursosignal.domain.signals.NewsAnalyzer
import bzh.dargio.boursosignal.domain.signals.NewsSentiment
import bzh.dargio.boursosignal.domain.signals.PriceAlertRule
import bzh.dargio.boursosignal.domain.signals.Regime
import bzh.dargio.boursosignal.domain.signals.StrategyConfig
import kotlinx.coroutines.flow.first
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap

/**
 * Conseils et alertes sur les positions détenues (réel + test), PARTAGÉS par les
 * écrans et les tâches de fond. Mêmes entrées partout — cours, stratégie, actualité,
 * météo du marché, ancre d'allègement — pour qu'un « Vendre » affiché soit toujours
 * un « Vendre » notifié. L'app ne vend jamais : elle prévient.
 */
object PositionAlerts {

    private data class Held(val ticker: String, val avgPrice: Double, val isTest: Boolean, val entryDate: String?)

    private const val NEWS_TTL_MS = 30 * 60 * 1000L
    private val ATTENTION = setOf("SELL", "TRIM")
    private val newsCache = ConcurrentHashMap<String, Pair<Long, NewsSentiment>>()
    @Volatile private var universeNames: Map<String, String>? = null

    /** Conseil de sortie calculé avec les entrées de référence (met à jour l'ancre d'allègement). */
    suspend fun adviceFor(
        container: AppContainer,
        ticker: String,
        avgPrice: Double,
        candles: List<Candle>,
        cfg: StrategyConfig,
        regime: Regime?,
        entryDate: String? = null,
        portfolio: String? = null,   // "reel" | "test" : enregistre le conseil pour le bilan (§23-1)
    ): ExitAdvice {
        val advice = ExitAdvisor.advise(
            ticker, candles, avgPrice, cfg, sentimentFor(container, ticker),
            lastTrimPrice = container.settings.trimAnchor(ticker), regime = regime, entryDate = entryDate,
        )
        container.settings.setTrimAnchor(ticker, advice.trimAnchor)
        if (portfolio != null && advice.action != ExitAction.HOLD && candles.isNotEmpty()) {
            container.adviceRepository.record(ticker, advice.action.name, portfolio, candles.last().date, advice.price, regime?.name)
        }
        return advice
    }

    /**
     * Notifie un conseil s'il est nouveau : une seule alerte par changement d'avis.
     * @param allowSell autorise l'alerte « Vendre » à cet instant
     * @param allowTrim autorise l'alerte « Alléger » à cet instant
     */
    suspend fun notifyIfNew(
        context: Context,
        container: AppContainer,
        ticker: String,
        isTest: Boolean,
        advice: ExitAdvice,
        allowSell: Boolean,
        allowTrim: Boolean,
    ) {
        val settings = container.settings
        val dedupKey = if (isTest) "test:$ticker" else ticker
        // Garde-fou « déjà vendu » : on relit la position juste avant d'alerter. Un calcul
        // lancé avant la vente (écran ouvert, tâche de fond en cours) ne doit rien envoyer.
        if (!isStillHeld(container, ticker, isTest)) {
            settings.setLastExitNotified(dedupKey, null)
            Notifications.cancelExit(context, ticker, isTest)
            return
        }
        if (!settings.notificationsEnabled) return
        // Pilote automatique : il vend lui-même les positions test et notifie l'ordre passé ;
        // pas d'alerte « Vendre / Alléger » en double pour ces positions.
        if (isTest && settings.autoSellsTest) return
        val baseId = (ticker.hashCode() and 0xffff) + (if (isTest) 10 else 0)
        val reason = advice.reasons.firstOrNull() ?: "Conditions réunies"
        val already = settings.lastExitNotified(dedupKey)
        val key = advice.action.name
        when (advice.action) {
            ExitAction.SELL -> if (key != already && allowSell) {
                Notifications.notifyExit(context, baseId + 1, ticker, displayName(container, ticker), reason, isTest)
                settings.setLastExitNotified(dedupKey, key)
            }
            ExitAction.TRIM -> if (key != already && allowTrim) {
                Notifications.notifyTrim(context, baseId + 4, ticker, displayName(container, ticker), reason, isTest)
                settings.setLastExitNotified(dedupKey, key)
            }
            ExitAction.HOLD -> settings.setLastExitNotified(dedupKey, null)
        }
    }

    /** La position est-elle toujours détenue (lecture fraîche de la base) ? */
    suspend fun isStillHeld(container: AppContainer, ticker: String, isTest: Boolean): Boolean =
        if (isTest) {
            container.paperRepository.isEnabled() &&
                container.paperRepository.observePositions().first().any { it.ticker == ticker && it.quantity > 1e-9 }
        } else {
            (container.portfolioRepository.position(ticker)?.quantity ?: 0.0) > 1e-9
        }

    /** Portefeuille(s) où la valeur est détenue : « Réel », « Test », « Réel + Test » ou null. */
    suspend fun heldWhere(container: AppContainer, ticker: String): String? {
        val real = isStillHeld(container, ticker, false)
        val test = isStillHeld(container, ticker, true)
        return when {
            real && test -> "Réel + Test"
            real -> "Réel"
            test -> "Test"
            else -> null
        }
    }

    /**
     * Vérifie toutes les positions détenues (tâches de fond). « Vendre » part dès la
     * détection, même hors de la plage choisie, mais jamais la nuit (22h–7h : délivré
     * au premier passage du matin) ; « Alléger » respecte la plage horaire.
     */
    suspend fun checkHeld(context: Context, container: AppContainer, now: LocalDateTime): Int {
        val settings = container.settings
        val cfg = container.strategyRepository.activeConfig()
        val regime = container.marketScannerService.regimeFromCache()?.regime
        val inWindow = settings.notificationsEnabled && settings.isWithinNotifyWindow(now)
        val daytime = now.hour in 7..21

        val held = mutableListOf<Held>()
        for (p in container.portfolioRepository.observePositions().first()) {
            held += Held(p.ticker, p.avgPrice, false, container.portfolioRepository.entryDate(p.ticker))
        }
        if (container.paperRepository.isEnabled()) {
            for (p in container.paperRepository.observePositions().first()) {
                held += Held(p.ticker, p.avgPrice, true, p.openedDate)
            }
        }
        var pending = 0
        val today = now.toLocalDate().toString()
        val calendarChecked = HashSet<String>()
        for (h in held) {
            val candles = container.marketRepository.refresh(h.ticker).getOrNull()
                ?: container.marketRepository.cachedCandles(h.ticker)
            if (candles.isEmpty()) continue
            val advice = adviceFor(container, h.ticker, h.avgPrice, candles, cfg, regime, h.entryDate, if (h.isTest) "test" else "reel")
            if (advice.action != ExitAction.HOLD) pending++
            notifyIfNew(context, container, h.ticker, h.isTest, advice, allowSell = inWindow || daytime, allowTrim = inWindow)
            if (inWindow && calendarChecked.add(h.ticker)) checkEarnings(context, container, h.ticker, today, cfg.earningsBlackoutDays)
        }
        return pending
    }

    /** Publication de résultats proche sur une position détenue : une alerte par publication (§23-4). */
    private suspend fun checkEarnings(context: Context, container: AppContainer, ticker: String, today: String, days: Int) {
        val events = container.calendarRepository.events(ticker) ?: return
        val date = events.earningsDate ?: return
        if (!EarningsGuard.earningsSoon(today, events, days)) return
        if (container.settings.earningsNotified(ticker) == date) return
        Notifications.notifyEarnings(context, ticker, displayName(container, ticker), date, heldWhere(container, ticker))
        container.settings.setEarningsNotified(ticker, date)
    }

    /**
     * Alertes de prix (§23-5) : notifiées une seule fois au franchissement du seuil,
     * en journée ; l'alerte se désactive ensuite.
     */
    suspend fun checkPriceAlerts(context: Context, container: AppContainer, now: LocalDateTime) {
        val alerts = container.priceAlertRepository.active()
        if (alerts.isEmpty()) return
        val settings = container.settings
        val allowed = settings.notificationsEnabled && (settings.isWithinNotifyWindow(now) || now.hour in 7..21)
        if (!allowed) return
        for ((ticker, list) in alerts.groupBy { it.ticker }) {
            val candles = container.marketRepository.refresh(ticker).getOrNull()
                ?: container.marketRepository.cachedCandles(ticker)
            val price = candles.lastOrNull()?.close ?: continue
            for (a in list) {
                if (PriceAlertRule.isTriggered(a.above, a.level, price)) {
                    Notifications.notifyPriceAlert(context, a.id, ticker, displayName(container, ticker), a.above, a.level, price)
                    container.priceAlertRepository.markTriggered(a.id, price)
                }
            }
        }
    }

    /** Positions dont le dernier conseil notifié est « Vendre » ou « Alléger » (à surveiller). */
    suspend fun attentionNames(container: AppContainer): List<String> {
        val settings = container.settings
        val names = LinkedHashSet<String>()
        for (p in container.portfolioRepository.observePositions().first()) {
            if (settings.lastExitNotified(p.ticker) in ATTENTION) names += displayName(container, p.ticker)
        }
        if (container.paperRepository.isEnabled()) {
            for (p in container.paperRepository.observePositions().first()) {
                if (settings.lastExitNotified("test:${p.ticker}") in ATTENTION) names += displayName(container, p.ticker)
            }
        }
        return names.toList()
    }

    /** Prévient quand la météo du marché (CAC 40) change — une alerte par changement. */
    suspend fun checkRegime(context: Context, container: AppContainer, now: LocalDateTime, refreshIndex: Boolean) {
        if (refreshIndex) container.marketRepository.refresh(MarketRegimeEvaluator.INDEX_TICKER)
        val reading = container.marketScannerService.regimeFromCache() ?: return
        val settings = container.settings
        val notifEnabled = settings.notificationsEnabled
        val inWindow = notifEnabled && settings.isWithinNotifyWindow(now)
        val daytime = now.hour in 7..21
        val prev = settings.lastRegime?.let { runCatching { Regime.valueOf(it) }.getOrNull() }
        val cur = reading.regime
        if (prev == null || !notifEnabled) {
            settings.lastRegime = cur.name // 1re lecture ou notifications coupées : mémoriser sans alerter
            return
        }
        if (cur == prev) return
        val why = reading.reasons.firstOrNull().orEmpty()
        val delivered = when {
            cur == Regime.RISK_OFF && (inWindow || daytime) -> {
                Notifications.notifyMarket(
                    context, "Marché en repli : achats suspendus",
                    "$why. Je ne propose plus de nouveaux achats et je surveille tes positions (alléger / vendre).",
                ); true
            }
            cur == Regime.CAUTION && inWindow -> {
                Notifications.notifyMarket(
                    context,
                    if (prev == Regime.RISK_OFF) "Marché en voie d'amélioration" else "Marché fragile : prudence",
                    "$why. Seuls les achats les plus solides sont proposés.",
                ); true
            }
            cur == Regime.RISK_ON && inWindow -> {
                Notifications.notifyMarket(
                    context, "Marché redevenu favorable",
                    "Le CAC 40 s'est repris : les signaux d'achat sont de nouveau actifs.",
                ); true
            }
            else -> false
        }
        if (delivered) settings.lastRegime = cur.name
    }

    /** Sentiment de l'actualité, mis en cache 30 min pour rester léger. */
    private suspend fun sentimentFor(container: AppContainer, ticker: String): NewsSentiment {
        val nowMs = System.currentTimeMillis()
        newsCache[ticker]?.let { (at, s) -> if (nowMs - at < NEWS_TTL_MS) return s }
        val news = container.newsProvider.forQuery(displayName(container, ticker)).getOrDefault(emptyList())
        val s = NewsAnalyzer.sentimentOf(news.map { it.title }).first
        newsCache[ticker] = nowMs to s
        return s
    }

    /** Nom de l'entreprise (ex. « Accor ») plutôt que son code boursier (« AC.PA »). */
    fun displayName(container: AppContainer, ticker: String): String {
        val shown = container.marketScannerService.displayName(ticker)
        if (shown.isNotBlank() && shown != ticker) return shown
        val names = universeNames
            ?: runCatching { container.universeProvider.load().associate { it.ticker to it.name } }
                .getOrDefault(emptyMap()).also { universeNames = it }
        return names[ticker] ?: ticker
    }
}
