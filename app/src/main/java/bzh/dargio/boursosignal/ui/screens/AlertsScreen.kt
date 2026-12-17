package bzh.dargio.boursosignal.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import bzh.dargio.boursosignal.data.local.NotificationLogEntity
import bzh.dargio.boursosignal.data.local.SignalEntity
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.ui.theme.BearRed
import bzh.dargio.boursosignal.ui.theme.BullGreen
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DATE_TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH'h'mm")
private val AMBER = Color(0xFFF59E0B)
private val NEUTRAL = Color(0xFF6B7280)

/** Une ligne de l'écran : signal de la watchlist ou notification envoyée (conseil, prix, marché…). */
private sealed class AlertItem(val createdAt: Long, val key: String) {
    class Signal(val s: SignalEntity) : AlertItem(s.createdAt, "s${s.id}")
    class Sent(val n: NotificationLogEntity) : AlertItem(n.createdAt, "n${n.id}")
}

private fun stampOf(millis: Long, fallback: String = ""): String =
    runCatching { Instant.ofEpochMilli(millis).atZone(ZoneId.of("Europe/Paris")).format(DATE_TIME) }.getOrDefault(fallback)

private fun kindLabel(kind: String): Pair<String, Color> = when (kind) {
    "SELL" -> "▼ VENDRE" to BearRed
    "TRIM" -> "◐ ALLÉGER" to AMBER
    "PRICE" -> "● ALERTE DE PRIX" to AMBER
    "EARNINGS" -> "● RÉSULTATS" to AMBER
    "MARKET" -> "● MARCHÉ" to NEUTRAL
    "WEEKLY" -> "● BILAN" to NEUTRAL
    "AUTO_BUY" -> "▲ PILOTE AUTO · ACHAT" to BullGreen
    "AUTO_TRIM" -> "◐ PILOTE AUTO · ALLÈGEMENT" to AMBER
    "AUTO_SELL" -> "▼ PILOTE AUTO · VENTE" to BearRed
    "AUTO_RECAP" -> "● PILOTE AUTO · BILAN DU JOUR" to NEUTRAL
    else -> "● ALERTE" to NEUTRAL
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlertsScreen(container: AppContainer, onOpen: (String) -> Unit, onRoute: (String) -> Unit = {}) {
    val signals by container.signalRepository.observeAll().collectAsState(initial = emptyList())
    val sent by container.notificationLogRepository.observeAll().collectAsState(initial = emptyList())
    val items = remember(signals, sent) {
        (signals.map { AlertItem.Signal(it) } + sent.map { AlertItem.Sent(it) }).sortedByDescending { it.createdAt }
    }
    val scope = rememberCoroutineScope()
    var confirmClear by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Alertes") },
                actions = {
                    if (items.isNotEmpty()) {
                        IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.DeleteSweep, "Tout vider") }
                    }
                },
            )
        },
    ) { padding ->
        if (items.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) {
                Text("Aucune alerte pour l'instant.", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Chaque notification apparaît ici : signaux d'achat ou de vente, conseils « Vendre » ou « Alléger » " +
                        "sur tes positions, ordres du pilote automatique (test), alertes de prix, résultats, météo du marché et bilan.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(items, key = { it.key }) { item ->
                    when (item) {
                        is AlertItem.Signal -> SignalCard(container, item.s, onOpen) {
                            scope.launch { container.signalRepository.delete(item.s.id) }
                        }
                        is AlertItem.Sent -> SentCard(item.n, onOpen, onRoute) {
                            scope.launch { container.notificationLogRepository.delete(item.n.id) }
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch {
                        container.signalRepository.clearAll()
                        container.notificationLogRepository.clearAll()
                    }
                    confirmClear = false
                }) { Text("Tout vider") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuler") } },
            title = { Text("Vider les alertes ?") },
            text = { Text("Toutes les alertes seront effacées. Cela n'affecte ni tes positions ni tes portefeuilles.") },
        )
    }
}

@Composable
private fun SignalCard(container: AppContainer, s: SignalEntity, onOpen: (String) -> Unit, onDelete: () -> Unit) {
    val buy = s.type == "BUY"
    val name = remember(s.ticker) { container.marketScannerService.displayName(s.ticker).ifBlank { s.ticker } }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { onOpen(s.ticker) }.padding(start = 16.dp, top = 12.dp, bottom = 12.dp)) {
                Text(
                    "${if (buy) "▲ ACHAT" else "▼ VENTE"} · $name",
                    color = if (buy) BullGreen else BearRed,
                    fontWeight = FontWeight.Bold,
                )
                Text("Reçue le ${stampOf(s.createdAt, s.date)}", style = MaterialTheme.typography.labelSmall)
                Text("Cours ${"%.2f €".format(s.price)} · séance ${s.date} · score ${"%.1f".format(s.score)}",
                    style = MaterialTheme.typography.bodySmall)
                Text(s.reasons, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "Supprimer cette alerte") }
        }
    }
}

@Composable
private fun SentCard(n: NotificationLogEntity, onOpen: (String) -> Unit, onRoute: (String) -> Unit, onDelete: () -> Unit) {
    val (label, color) = kindLabel(n.kind)
    val target: (() -> Unit)? = when {
        n.ticker != null -> { { onOpen(n.ticker) } }
        n.route != null -> { { onRoute(n.route) } }
        else -> null
    }
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier.weight(1f)
                    .then(if (target != null) Modifier.clickable { target() } else Modifier)
                    .padding(start = 16.dp, top = 12.dp, bottom = 12.dp),
            ) {
                Text(label, color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium)
                Text(n.title, fontWeight = FontWeight.SemiBold)
                Text("Reçue le ${stampOf(n.createdAt)}", style = MaterialTheme.typography.labelSmall)
                if (n.body.isNotBlank()) Text(n.body, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "Supprimer cette alerte") }
        }
    }
}
