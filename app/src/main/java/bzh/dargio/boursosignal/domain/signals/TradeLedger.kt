package bzh.dargio.boursosignal.domain.signals

import kotlin.math.min

/** Une ligne de journal (achat ou vente), quelle que soit sa source (test ou réel). */
data class LedgerTrade(
    val id: Long,
    val ticker: String,
    val isBuy: Boolean,
    val quantity: Double,
    val price: Double,
    val fees: Double,
)

/**
 * Détail chiffré d'une ligne du journal, reconstitué en rejouant l'historique.
 *
 * - Achat : [gross] = quantité × prix, [cashFlow] = total payé (frais inclus),
 *   [pruAfter] = PRU de la position après l'achat.
 * - Vente : [pruBefore] = PRU au moment de la vente, [costBasis] = quantité × PRU,
 *   [cashFlow] = produit net encaissé (frais de vente déduits),
 *   [margin] = produit net − coût de revient (même calcul que la fenêtre de vente),
 *   [buyFeesShare] = part des frais d'achat imputée (portefeuille test, où le PRU est hors frais),
 *   [netResult] = résultat tous frais inclus, [netResultPct] en % du capital engagé.
 */
data class TradeDetail(
    val id: Long,
    val isBuy: Boolean,
    val gross: Double,
    val fees: Double,
    val cashFlow: Double,
    val pruBefore: Double?,
    val pruAfter: Double,
    val quantityAfter: Double,
    val costBasis: Double? = null,
    val margin: Double? = null,
    val marginPct: Double? = null,
    val buyFeesShare: Double = 0.0,
    val netResult: Double? = null,
    val netResultPct: Double? = null,
    /** Vrai si le journal ne contient pas assez d'achats pour couvrir la vente (saisie manuelle, lignes supprimées…). */
    val incomplete: Boolean = false,
)

/** Résultat réalisé cumulé (ventes uniquement). */
data class RealizedSummary(val total: Double, val sales: Int, val winners: Int, val losers: Int)

/**
 * Rejoue un journal dans l'ordre chronologique pour retrouver, à chaque vente,
 * le PRU de l'époque et donc la plus/moins-value réalisée.
 *
 * [feesInPru] = true pour le portefeuille réel (le PRU intègre les frais d'achat,
 * comme `PortfolioRepository.recordTransaction`), false pour le portefeuille test
 * (PRU hors frais, frais d'achat prélevés sur les liquidités : on les impute alors
 * proportionnellement aux ventes pour obtenir un résultat tous frais inclus).
 */
object TradeLedger {
    private const val EPS = 1e-9

    private class State {
        var qty = 0.0
        var avg = 0.0
        var feePool = 0.0
    }

    /** [chronological] doit être trié du plus ancien au plus récent. */
    fun replay(chronological: List<LedgerTrade>, feesInPru: Boolean): Map<Long, TradeDetail> {
        val states = HashMap<String, State>()
        val out = LinkedHashMap<Long, TradeDetail>()
        for (t in chronological) {
            val s = states.getOrPut(t.ticker) { State() }
            val gross = t.quantity * t.price
            if (t.isBuy) {
                val before = if (s.qty > EPS) s.avg else null
                val added = gross + if (feesInPru) t.fees else 0.0
                val newQty = s.qty + t.quantity
                s.avg = if (newQty > EPS) (s.qty * s.avg + added) / newQty else 0.0
                s.qty = newQty
                if (!feesInPru) s.feePool += t.fees
                out[t.id] = TradeDetail(t.id, true, gross, t.fees, gross + t.fees, before, s.avg, s.qty)
            } else {
                val proceeds = gross - t.fees
                if (s.qty <= EPS) {
                    out[t.id] = TradeDetail(t.id, false, gross, t.fees, proceeds, null, 0.0, 0.0, incomplete = true)
                    continue
                }
                val pru = s.avg
                val covered = min(t.quantity, s.qty)
                val incomplete = t.quantity - s.qty > EPS
                val costBasis = t.quantity * pru
                val margin = proceeds - costBasis
                val feeShare = if (feesInPru) 0.0 else s.feePool * covered / s.qty
                val net = margin - feeShare
                val engaged = costBasis + feeShare
                s.feePool -= feeShare
                s.qty -= covered
                if (s.qty <= EPS) { s.qty = 0.0; s.avg = 0.0; s.feePool = 0.0 }
                out[t.id] = TradeDetail(
                    id = t.id, isBuy = false, gross = gross, fees = t.fees, cashFlow = proceeds,
                    pruBefore = pru, pruAfter = s.avg, quantityAfter = s.qty,
                    costBasis = costBasis, margin = margin,
                    marginPct = if (costBasis > EPS) margin / costBasis * 100 else null,
                    buyFeesShare = feeShare, netResult = net,
                    netResultPct = if (engaged > EPS) net / engaged * 100 else null,
                    incomplete = incomplete,
                )
            }
        }
        return out
    }

    fun summary(details: Collection<TradeDetail>): RealizedSummary {
        val sales = details.filter { !it.isBuy && it.netResult != null }
        return RealizedSummary(
            total = sales.sumOf { it.netResult!! },
            sales = sales.size,
            winners = sales.count { it.netResult!! > 0 },
            losers = sales.count { it.netResult!! < 0 },
        )
    }

    /** Plus/moins-value latente d'un lot acheté, au cours [price] (frais d'achat inclus). */
    fun latentOnBuy(detail: TradeDetail, quantity: Double, price: Double): Pair<Double, Double?> {
        val value = quantity * price
        val pnl = value - detail.cashFlow
        return pnl to if (detail.cashFlow > EPS) pnl / detail.cashFlow * 100 else null
    }
}
