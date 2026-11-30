package bzh.dargio.boursosignal.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import bzh.dargio.boursosignal.domain.signals.RealizedSummary
import bzh.dargio.boursosignal.domain.signals.TradeDetail
import bzh.dargio.boursosignal.domain.signals.TradeLedger
import bzh.dargio.boursosignal.ui.theme.BearRed
import bzh.dargio.boursosignal.ui.theme.BullGreen

private fun money(v: Double) = "%.2f €".format(v)
private fun signedMoney(v: Double) = "%+.2f €".format(v)

/** Bandeau de synthèse au-dessus d'un journal : résultat réalisé cumulé des ventes. */
@Composable
internal fun RealizedSummaryCard(summary: RealizedSummary) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (summary.sales == 0) {
                Text("Aucune vente pour l'instant : pas encore de gain ni de perte réalisés.", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Résultat réalisé (tous frais inclus)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Text(signedMoney(summary.total), fontWeight = FontWeight.Bold,
                        color = if (summary.total >= 0) BullGreen else BearRed)
                }
                Text("${summary.sales} vente(s) · ${summary.winners} gagnante(s) · ${summary.losers} perdante(s)",
                    style = MaterialTheme.typography.bodySmall)
            }
            Text("Touche une ligne du journal pour voir son détail.", style = MaterialTheme.typography.labelSmall)
        }
    }
}

/**
 * Ligne de journal dépliable. Repliée : type, quantité, valeur, prix, date (+ résultat
 * pour une vente). Dépliée : détail des montants, PRU de l'époque et plus/moins-value.
 */
@Composable
internal fun JournalEntryCard(
    key: String,
    isBuy: Boolean,
    title: String,
    subtitle: String?,
    detail: TradeDetail?,
    quantity: Double,
    currentPrice: Double?,
    stillHeld: Boolean,
    feesInPru: Boolean,
    trailing: (@Composable () -> Unit)? = null,
    footer: @Composable () -> Unit = {},
) {
    var expanded by rememberSaveable(key) { mutableStateOf(false) }
    val result = detail?.netResult
    Card(Modifier.fillMaxWidth().clickable { expanded = !expanded }) {
        Column(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = if (trailing == null) 12.dp else 0.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                    if (!isBuy && result != null) {
                        Text(
                            "Résultat ${signedMoney(result)}" + (detail?.netResultPct?.let { " (%+.1f %%)".format(it) } ?: ""),
                            fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall,
                            color = if (result >= 0) BullGreen else BearRed,
                        )
                    }
                    if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall)
                    footer()
                }
                Icon(if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "Masquer le détail" else "Voir le détail")
                trailing?.invoke()
            }
            if (expanded) {
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Column(Modifier.padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (detail == null) {
                        Text("Détail indisponible.", style = MaterialTheme.typography.bodySmall)
                    } else if (isBuy) BuyDetail(detail, quantity, currentPrice, stillHeld)
                    else SellDetail(detail, feesInPru)
                }
            }
        }
    }
}

@Composable
private fun BuyDetail(d: TradeDetail, quantity: Double, currentPrice: Double?, stillHeld: Boolean) {
    LineItem("Montant brut", money(d.gross))
    LineItem("Frais d'achat", money(d.fees))
    LineItem("Total payé", money(d.cashFlow))
    d.pruBefore?.let { LineItem("PRU avant cet achat", money(it)) }
    LineItem("PRU après cet achat", money(d.pruAfter))
    LineItem("Quantité détenue ensuite", "%.0f".format(d.quantityAfter))
    if (stillHeld && currentPrice != null && currentPrice > 0) {
        val (pnl, pct) = TradeLedger.latentOnBuy(d, quantity, currentPrice)
        LineItem("Valeur actuelle de ce lot", money(quantity * currentPrice))
        MarginLine(pnl, pct, label = "Latent sur ce lot (frais inclus)")
    } else if (!stillHeld) {
        Text("Position soldée depuis : le gain ou la perte figure sur la ligne de vente.", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun SellDetail(d: TradeDetail, feesInPru: Boolean) {
    LineItem("Montant brut", money(d.gross))
    LineItem("Frais de vente", "-" + money(d.fees))
    LineItem("Produit net encaissé", money(d.cashFlow))
    if (d.pruBefore == null || d.margin == null) {
        Text("PRU inconnu : aucun achat correspondant dans le journal (ligne supprimée ou position saisie à la main).",
            style = MaterialTheme.typography.labelSmall)
        return
    }
    LineItem("PRU au moment de la vente", money(d.pruBefore))
    LineItem("Coût de revient", money(d.costBasis ?: 0.0))
    MarginLine(d.margin, d.marginPct)
    if (feesInPru) {
        Text("Les frais d'achat sont déjà inclus dans le PRU : c'est le résultat net de l'opération.",
            style = MaterialTheme.typography.labelSmall)
    } else {
        LineItem("Frais d'achat imputés", "-" + money(d.buyFeesShare))
        MarginLine(d.netResult ?: d.margin, d.netResultPct, label = "Résultat net (tous frais)")
    }
    if (d.quantityAfter > 0) LineItem("Restant après la vente", "%.0f".format(d.quantityAfter))
    if (d.incomplete) {
        Text("Attention : le journal ne contient pas tous les achats correspondants, le calcul est partiel.",
            style = MaterialTheme.typography.labelSmall, color = BearRed)
    }
}
