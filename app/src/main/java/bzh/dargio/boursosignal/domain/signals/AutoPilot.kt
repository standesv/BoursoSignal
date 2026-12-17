package bzh.dargio.boursosignal.domain.signals

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.floor

/**
 * Réglages du pilote automatique. Il ne s'applique JAMAIS au portefeuille réel :
 * uniquement au portefeuille test (argent fictif).
 */
data class AutoPilotConfig(
    val buyEnabled: Boolean = true,
    val sellEnabled: Boolean = true,
    /** Nombre maximal de lignes détenues en même temps. */
    val maxPositions: Int = 6,
    /** Nombre maximal de nouveaux achats par jour. */
    val maxBuysPerDay: Int = 2,
    /** Part du portefeuille toujours gardée en liquidités (%). */
    val cashReservePct: Double = 10.0,
    /** Délai minimal avant de racheter une valeur vendue (jours calendaires). */
    val cooldownDays: Int = 5,
    /** Part vendue sur un conseil « Alléger ». */
    val trimFraction: Double = 0.5,
    /** Nombre maximal de lignes d'un même secteur. */
    val maxPerSector: Int = 2,
    /** Montant minimal d'un achat (sinon les frais minimum pèsent trop). */
    val minOrderAmount: Double = 250.0,
)

/** Une position test et le conseil de sortie calculé dessus. */
data class AutoHolding(
    val ticker: String,
    val quantity: Double,
    val price: Double,
    val action: ExitAction,
    val reason: String,
    /** Vrai si un allègement automatique a déjà été fait depuis le dernier « Conserver ». */
    val alreadyTrimmed: Boolean = false,
    val sector: String? = null,
)

/** Une idée d'achat du scanner (déjà filtrée : météo, plan, résultats, PEA). */
data class AutoCandidate(
    val ticker: String,
    val price: Double,
    val score: Double,
    val reason: String,
    val plan: TradePlan? = null,
    val sector: String? = null,
)

enum class AutoOrderKind { BUY, SELL, TRIM }

/** Ordre fictif décidé par le pilote. [quantity] = null : tout vendre. */
data class AutoOrder(
    val ticker: String,
    val kind: AutoOrderKind,
    val quantity: Int?,
    val price: Double,
    val reason: String,
)

/**
 * Décisions du pilote automatique (pur, testé) : mêmes conseils que ceux notifiés
 * en mode manuel, mais exécutés sur le portefeuille test, avec des garde-fous.
 */
object AutoPilot {

    /** Ordres seulement en pleine séance : ni pré-ouverture, ni fixing de clôture. */
    val FIRST_ORDER: LocalTime = LocalTime.of(9, 5)
    val LAST_ORDER: LocalTime = LocalTime.of(17, 25)

    fun canTrade(now: LocalDateTime): Boolean {
        if (!MarketClock.isOpen(now)) return false
        val t = now.toLocalTime()
        return !t.isBefore(FIRST_ORDER) && !t.isAfter(LAST_ORDER)
    }

    /**
     * @param cash liquidités du portefeuille test
     * @param equity valeur totale (liquidités + positions)
     * @param lastSales date de la dernière vente par valeur (pour le délai de rachat)
     * @param buysToday achats automatiques déjà passés aujourd'hui
     * @param fee profil de frais simulé
     */
    fun decide(
        now: LocalDateTime,
        cfg: AutoPilotConfig,
        strategy: StrategyConfig,
        cash: Double,
        equity: Double,
        holdings: List<AutoHolding>,
        candidates: List<AutoCandidate>,
        lastSales: Map<String, LocalDate>,
        buysToday: Int,
        fee: FeeProfile = FeeProfile.NONE,
    ): List<AutoOrder> {
        if (!canTrade(now)) return emptyList()
        val orders = mutableListOf<AutoOrder>()
        var freeCash = cash
        val soldOut = HashSet<String>()

        // 1. Ventes d'abord : elles protègent le capital et libèrent des liquidités.
        if (cfg.sellEnabled) {
            for (h in holdings) {
                if (h.price <= 0.0 || h.quantity <= 0.0) continue
                when (h.action) {
                    ExitAction.SELL -> {
                        orders += AutoOrder(h.ticker, AutoOrderKind.SELL, null, h.price, h.reason)
                        soldOut += h.ticker
                        val gross = h.quantity * h.price
                        freeCash += gross - fee.feeFor(gross)
                    }
                    ExitAction.TRIM -> {
                        if (h.alreadyTrimmed) continue
                        val q = floor(h.quantity * cfg.trimFraction).toInt()
                        if (q < 1) continue // une seule action : on la garde, le stop suiveur la protège
                        orders += AutoOrder(h.ticker, AutoOrderKind.TRIM, q, h.price, h.reason)
                        val gross = q * h.price
                        freeCash += gross - fee.feeFor(gross)
                    }
                    ExitAction.HOLD -> Unit
                }
            }
        }

        // 2. Achats : meilleures idées, dans la limite des places, du budget et des garde-fous.
        if (!cfg.buyEnabled) return orders
        val held = holdings.map { it.ticker }.toSet()
        var openLines = holdings.count { it.ticker !in soldOut }
        var buysLeft = cfg.maxBuysPerDay - buysToday
        val sectorCount = HashMap<String, Int>()
        holdings.filter { it.ticker !in soldOut }.forEach { h -> h.sector?.let { sectorCount[it] = (sectorCount[it] ?: 0) + 1 } }
        val reserve = equity * cfg.cashReservePct / 100.0
        val today = now.toLocalDate()

        for (c in candidates.sortedByDescending { it.score }) {
            if (openLines >= cfg.maxPositions || buysLeft <= 0) break
            if (c.ticker in held || c.price <= 0.0) continue
            val sold = lastSales[c.ticker]
            if (sold != null && ChronoUnit.DAYS.between(sold, today) < cfg.cooldownDays) continue
            if (c.sector != null && (sectorCount[c.sector] ?: 0) >= cfg.maxPerSector) continue

            val budget = freeCash - reserve
            if (budget < cfg.minOrderAmount) break
            var qty = if (c.plan != null) {
                TradePlanner.size(c.plan, equity, budget, strategy).quantity
            } else {
                floor(minOf(equity * strategy.maxPositionPct / 100.0, budget) / c.price).toInt()
            }
            // Frais compris dans le budget.
            while (qty > 0 && qty * c.price + fee.feeFor(qty * c.price) > budget) qty--
            if (qty <= 0 || qty * c.price < cfg.minOrderAmount) continue

            orders += AutoOrder(c.ticker, AutoOrderKind.BUY, qty, c.price, c.reason)
            val cost = qty * c.price
            freeCash -= cost + fee.feeFor(cost)
            openLines++
            buysLeft--
            c.sector?.let { sectorCount[it] = (sectorCount[it] ?: 0) + 1 }
        }
        return orders
    }
}
