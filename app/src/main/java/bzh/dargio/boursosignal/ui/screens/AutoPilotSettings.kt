package bzh.dargio.boursosignal.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.domain.signals.AutoPilot
import bzh.dargio.boursosignal.work.AutoPilotRunner
import kotlinx.coroutines.launch
import java.time.LocalDateTime
import java.time.ZoneId

/** Réglages du pilote automatique (portefeuille test uniquement). */
@Composable
internal fun AutoPilotSettings(container: AppContainer, paperEnabled: Boolean) {
    val settings = container.settings
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(settings.autoPilotEnabled) }
    var buy by remember { mutableStateOf(settings.autoBuyEnabled) }
    var sell by remember { mutableStateOf(settings.autoSellEnabled) }
    var maxPos by remember { mutableStateOf(settings.autoMaxPositions) }
    var perDay by remember { mutableStateOf(settings.autoMaxBuysPerDay) }
    var reserve by remember { mutableStateOf(settings.autoCashReservePct) }
    var cooldown by remember { mutableStateOf(settings.autoCooldownDays) }
    var notifyOrders by remember { mutableStateOf(settings.autoNotifyOrders) }
    var recap by remember { mutableStateOf(settings.autoRecapEnabled) }
    var runMsg by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }

    Text("Pilote automatique (portefeuille test)", fontWeight = FontWeight.SemiBold)
    Text(
        "Au lieu de te notifier, l'app passe elle-même les ordres fictifs : achat des meilleures idées, " +
            "allègement et vente sur les conseils de sortie. Uniquement sur le portefeuille test : " +
            "le portefeuille réel n'est jamais touché, tu restes seul à passer tes ordres chez Boursorama.",
        style = MaterialTheme.typography.bodyMedium,
    )
    SwitchRow("Activer le pilote automatique", enabled, enabledSwitch = paperEnabled) {
        enabled = it; settings.autoPilotEnabled = it
    }
    if (!paperEnabled) {
        Text("Active d'abord le portefeuille test ci-dessus.", style = MaterialTheme.typography.bodySmall)
        return
    }
    if (!enabled) return

    SwitchRow("Acheter automatiquement", buy) { buy = it; settings.autoBuyEnabled = it }
    SwitchRow("Vendre et alléger automatiquement", sell) { sell = it; settings.autoSellEnabled = it }
    SwitchRow("Me notifier chaque ordre passé", notifyOrders) { notifyOrders = it; settings.autoNotifyOrders = it }
    Text(
        "Achat, allègement ou vente : montant, frais, résultat et liquidités restantes. Ces notifications ont " +
            "leur propre catégorie Android « Pilote automatique (test) » et partent même si les autres " +
            "notifications sont coupées. Désactivées, les ordres restent visibles dans l'écran Alertes.",
        style = MaterialTheme.typography.bodySmall,
    )
    SwitchRow("Bilan du soir (après la clôture)", recap) { recap = it; settings.autoRecapEnabled = it }
    ChoiceRow("Lignes détenues au maximum", listOf(3, 5, 6, 8, 10), maxPos, { "$it" }) { maxPos = it; settings.autoMaxPositions = it }
    ChoiceRow("Achats par jour au maximum", listOf(1, 2, 3, 5), perDay, { "$it" }) { perDay = it; settings.autoMaxBuysPerDay = it }
    ChoiceRow("Liquidités toujours gardées", listOf(0, 10, 20, 30), reserve, { "$it %" }) { reserve = it; settings.autoCashReservePct = it }
    ChoiceRow("Délai avant de racheter une valeur vendue", listOf(0, 3, 5, 10), cooldown, { "$it j" }) { cooldown = it; settings.autoCooldownDays = it }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Garde-fous", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
            listOf(
                "Ordres seulement en séance, de 9h05 à 17h25 (jamais avant l'ouverture ni au fixing).",
                "Aucun achat quand le marché est en repli (météo du CAC 40), ni juste avant des résultats.",
                "Taille de chaque achat selon le plan chiffré (stop, 1 % du capital risqué, 20 % max par ligne), frais compris.",
                "Pas plus de 2 lignes d'un même secteur, pas de rachat immédiat d'une valeur vendue.",
                "« Alléger » vend la moitié une seule fois ; « Vendre » solde la ligne.",
                "Chaque ordre est notifié (« Test · Pilote auto : … ») et noté dans le journal ; bilan chiffré le soir.",
            ).forEach { Text("· $it", style = MaterialTheme.typography.bodySmall) }
        }
    }

    OutlinedButton(
        enabled = !running,
        onClick = {
            running = true
            scope.launch {
                val now = LocalDateTime.now(ZoneId.of("Europe/Paris"))
                runMsg = if (!AutoPilot.canTrade(now)) {
                    "Marché fermé : le pilote passera ses ordres à la prochaine séance (de 9h05 à 17h25)."
                } else {
                    if (AutoPilotRunner.needsFreshScan(container, now)) container.marketScannerService.scan()
                    val n = AutoPilotRunner.run(context, container, now)
                    if (n == 0) "Aucun ordre à passer pour l'instant." else "$n ordre(s) fictif(s) passé(s) : voir le journal du portefeuille test."
                }
                running = false
            }
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(if (running) "Analyse en cours…" else "Lancer un passage maintenant") }
    runMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, enabledSwitch: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabledSwitch)
    }
}

@Composable
private fun ChoiceRow(label: String, options: List<Int>, selected: Int, show: (Int) -> String, onSelect: (Int) -> Unit) {
    Text(label, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { v -> FilterChip(selected = v == selected, onClick = { onSelect(v) }, label = { Text(show(v)) }) }
    }
}
