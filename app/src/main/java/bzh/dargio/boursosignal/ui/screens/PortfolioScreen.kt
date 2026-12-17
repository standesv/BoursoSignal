package bzh.dargio.boursosignal.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import bzh.dargio.boursosignal.data.local.PaperPositionEntity
import bzh.dargio.boursosignal.data.local.PaperTradeEntity
import bzh.dargio.boursosignal.data.local.PositionEntity
import bzh.dargio.boursosignal.data.local.TransactionEntity
import bzh.dargio.boursosignal.data.universe.UniverseEntry
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.work.PositionAlerts
import bzh.dargio.boursosignal.domain.signals.Diversification
import bzh.dargio.boursosignal.domain.signals.ExitAction
import bzh.dargio.boursosignal.domain.signals.HoldingWeight
import bzh.dargio.boursosignal.domain.signals.LedgerTrade
import bzh.dargio.boursosignal.domain.signals.TradeLedger
import bzh.dargio.boursosignal.domain.signals.ExitAdvice
import bzh.dargio.boursosignal.domain.signals.ExitAdvisor
import bzh.dargio.boursosignal.domain.signals.FeeProfile
import bzh.dargio.boursosignal.domain.signals.MarketClock
import bzh.dargio.boursosignal.domain.signals.NewsAnalyzer
import bzh.dargio.boursosignal.ui.theme.BearRed
import bzh.dargio.boursosignal.ui.theme.BullGreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private val AMBER = Color(0xFFF59E0B)

private enum class PortfolioMode { REAL, TEST }

/** Demande d'ouverture directe sur l'onglet Test (bilan du pilote automatique). */
object PortfolioNav {
    @Volatile private var wantTest = false
    fun requestTest() { wantTest = true }
    fun consumeTest(): Boolean = wantTest.also { wantTest = false }
}

private data class PositionView(val position: PositionEntity, val price: Double?, val priceDate: String?, val advice: ExitAdvice?)

/** Cours courant d'une position fictive + date de la séance correspondante. */
private data class PriceInfo(val price: Double, val date: String?, val advice: ExitAdvice?)

/** Date du jour sur la place de Paris (pour repérer un cours d'une séance antérieure). */
private fun parisToday(): String = LocalDate.now(ZoneId.of("Europe/Paris")).toString()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PortfolioScreen(container: AppContainer, onOpen: (String) -> Unit) {
    var mode by remember { mutableStateOf(if (PortfolioNav.consumeTest()) PortfolioMode.TEST else PortfolioMode.REAL) }
    var showAdd by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val cashState by container.portfolioRepository.observeCash().collectAsState(initial = null)

    // Noms d'entreprises résolus depuis l'univers Euronext (asset local), repli sur le scanner.
    val names by produceState(initialValue = emptyMap<String, String>()) {
        value = withContext(Dispatchers.IO) { container.universeProvider.load().associate { it.ticker to it.name } }
    }
    val nameOf: (String) -> String = { t ->
        names[t] ?: container.marketScannerService.displayName(t).takeIf { it.isNotBlank() && it != t } ?: t
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("Portefeuille") }) },
        floatingActionButton = {
            if (mode == PortfolioMode.REAL) {
                FloatingActionButton(onClick = { showAdd = true }) { Icon(Icons.Filled.Add, "Saisir une transaction") }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                SegmentedButton(
                    selected = mode == PortfolioMode.REAL,
                    onClick = { mode = PortfolioMode.REAL },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("Réel") }
                SegmentedButton(
                    selected = mode == PortfolioMode.TEST,
                    onClick = { mode = PortfolioMode.TEST },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("Test") }
            }

            when (mode) {
                PortfolioMode.REAL -> RealPortfolio(container, nameOf, onOpen)
                PortfolioMode.TEST -> TestPortfolio(container, nameOf, onOpen)
            }
        }
    }

    if (showAdd) {
        AddTransactionDialog(
            container = container,
            cashKnown = cashState != null,
            onDismiss = { showAdd = false },
            onConfirm = { ticker, type, qty, price, fees, date, cashBefore ->
                scope.launch { container.portfolioRepository.recordTransaction(ticker.uppercase(), type, qty, price, fees, date, cashBefore) }
                showAdd = false
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Portefeuille réel
// ---------------------------------------------------------------------------

@Composable
private fun RealPortfolio(container: AppContainer, nameOf: (String) -> String, onOpen: (String) -> Unit) {
    val positions by container.portfolioRepository.observePositions().collectAsState(initial = emptyList())
    val transactions by container.portfolioRepository.observeTransactions().collectAsState(initial = emptyList())
    val cashRow by container.portfolioRepository.observeCash().collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    val today = remember { parisToday() }
    val now = remember { LocalDateTime.now(ZoneId.of("Europe/Paris")) }

    val alertContext = LocalContext.current
    val views by produceState(initialValue = emptyList<PositionView>(), positions) {
        val cfg = container.strategyRepository.activeConfig()
        val regime = container.marketScannerService.regimeFromCache()?.regime
        value = positions.map { p ->
            val candles = container.marketRepository.refresh(p.ticker).getOrNull()
                ?: container.marketRepository.cachedCandles(p.ticker)
            val advice = if (candles.isNotEmpty()) PositionAlerts.adviceFor(
                container, p.ticker, p.avgPrice, candles, cfg, regime, container.portfolioRepository.entryDate(p.ticker), "reel",
            ).also { PositionAlerts.notifyIfNew(alertContext, container, p.ticker, false, it, allowSell = true, allowTrim = true) } else null
            PositionView(p, candles.lastOrNull()?.close, candles.lastOrNull()?.date, advice)
        }.sortedBy { priority(it.advice?.action) }
    }

    val cash = cashRow?.cash
    val positionsValue = views.sumOf { it.position.quantity * (it.price ?: it.position.avgPrice) }
    val invested = views.sumOf { it.position.quantity * it.position.avgPrice }
    val pnl = positionsValue - invested
    val total = (cash ?: 0.0) + positionsValue

    var editPos by remember { mutableStateOf<PositionEntity?>(null) }
    var sellPos by remember { mutableStateOf<PositionView?>(null) }
    var deletePos by remember { mutableStateOf<PositionEntity?>(null) }
    var deleteTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var showCash by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Valeur totale", style = MaterialTheme.typography.labelMedium)
                    TextButton(onClick = { showCash = true }) { Text(if (cash == null) "Définir les liquidités" else "Modifier les liquidités") }
                }
                Text("%.2f €".format(total), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                HorizontalDivider()
                LineItem("Solde disponible (liquidités)", if (cash == null) "à définir" else "%.2f €".format(cash))
                if (cash == null) {
                    Text(
                        "Liquidités non suivies : tes achats et ventes ne peuvent pas les mettre à jour tant que le " +
                            "point de départ est inconnu. Touche « Définir les liquidités » et saisis ton solde espèces " +
                            "actuel chez Boursorama ; ensuite chaque achat le débite et chaque vente le crédite.",
                        style = MaterialTheme.typography.bodySmall, color = AMBER,
                    )
                }
                LineItem("Positions (valeur actuelle)", "%.2f €".format(positionsValue))
                Text("P/L latent : %+.2f € (%+.1f %%)".format(pnl, if (invested > 0) pnl / invested * 100 else 0.0),
                    color = if (pnl >= 0) BullGreen else BearRed)
            }
        }

        // Diversification (§23-6) : poids par valeur et par secteur.
        DiversificationCard(remember(views, cash) {
            Diversification.warnings(
                views.map { v ->
                    HoldingWeight(
                        v.position.ticker, nameOf(v.position.ticker),
                        v.position.quantity * (v.price ?: v.position.avgPrice),
                        container.marketScannerService.sectorOf(v.position.ticker),
                    )
                },
                total,
            )
        })

        Text("Positions", fontWeight = FontWeight.SemiBold)
        if (views.isEmpty()) {
            Text("Aucune position. Saisis tes achats avec le bouton +, l'app te dira quand vendre.",
                style = MaterialTheme.typography.bodyMedium)
        } else views.forEach { v ->
            RealPositionCard(
                v = v,
                today = today,
                name = nameOf(v.position.ticker),
                onOpen = { onOpen(v.position.ticker) },
                onSell = { sellPos = v },
                onEdit = { editPos = v.position },
                onDelete = { deletePos = v.position },
            )
        }

        Text("Journal des transactions", fontWeight = FontWeight.SemiBold)
        // Gains/pertes reconstitués en rejouant le journal (PRU frais inclus, comme à la saisie).
        val ledger = remember(transactions) {
            TradeLedger.replay(
                transactions.sortedWith(compareBy<TransactionEntity>({ it.date }, { it.id }))
                    .map { LedgerTrade(it.id, it.ticker, it.type == "BUY", it.quantity, it.price, it.fees) },
                feesInPru = true,
            )
        }
        if (transactions.isEmpty()) {
            Text("Aucune transaction enregistrée.", style = MaterialTheme.typography.bodySmall)
        } else {
            RealizedSummaryCard(remember(ledger) { TradeLedger.summary(ledger.values) })
            transactions.forEach { t ->
                val held = views.firstOrNull { it.position.ticker == t.ticker }
                JournalEntryCard(
                    key = "real-${t.id}",
                    isBuy = t.type == "BUY",
                    title = "${if (t.type == "BUY") "▲ Achat" else "▼ Vente"} ${"%.0f".format(t.quantity)} ${nameOf(t.ticker)} · " +
                        "${"%.2f".format(t.price)} € · ${t.date}",
                    subtitle = if (t.fees > 0.0) "Frais ${"%.2f".format(t.fees)} €" else null,
                    detail = ledger[t.id],
                    quantity = t.quantity,
                    currentPrice = held?.price,
                    stillHeld = held != null,
                    feesInPru = true,
                    trailing = { IconButton(onClick = { deleteTx = t }) { Icon(Icons.Filled.Delete, "Supprimer la ligne") } },
                    footer = { PendingOpenNote(t.date, null, now) },
                )
            }
            Text("Gains et pertes recalculés à partir du journal : une correction manuelle de position n'y apparaît pas.",
                style = MaterialTheme.typography.labelSmall)
        }

        HorizontalDivider()
        Text(
            "Une fois définies, les liquidités sont débitées/créditées automatiquement à chaque transaction (frais inclus). " +
                "Modifie ou supprime une position en cas d'erreur de saisie.",
            style = MaterialTheme.typography.labelSmall,
        )
        // Marge de fin : le bouton + ne doit pas masquer la dernière ligne du journal.
        Spacer(Modifier.height(88.dp))
    }

    // --- Dialogues ---
    if (showCash) {
        AmountDialog(
            title = "Liquidités (espèces)",
            label = "Montant disponible (€)",
            initial = cash?.let { "%.2f".format(it) } ?: "",
            helper = "Montant non investi. Il sera ensuite ajusté automatiquement à chaque achat/vente.",
            onDismiss = { showCash = false },
            onConfirm = { amount -> scope.launch { container.portfolioRepository.setCash(amount) }; showCash = false },
        )
    }
    sellPos?.let { v ->
        SellRealDialog(
            ticker = v.position.ticker,
            name = nameOf(v.position.ticker),
            heldQty = v.position.quantity,
            price = v.price ?: v.position.avgPrice,
            avgPrice = v.position.avgPrice,
            onDismiss = { sellPos = null },
            cashKnown = cash != null,
            onConfirm = { qty, price, fees, cashBefore ->
                scope.launch { container.portfolioRepository.recordTransaction(v.position.ticker, "SELL", qty, price, fees, LocalDate.now().toString(), cashBefore) }
                sellPos = null
            },
        )
    }
    editPos?.let { p ->
        EditPositionDialog(
            position = p,
            name = nameOf(p.ticker),
            onDismiss = { editPos = null },
            onConfirm = { qty, pru ->
                scope.launch { container.portfolioRepository.updatePosition(p.ticker, qty, pru) }
                editPos = null
            },
        )
    }
    deletePos?.let { p ->
        ConfirmDialog(
            title = "Supprimer ${nameOf(p.ticker)} ?",
            message = "La position sera retirée du portefeuille. Les liquidités ne sont pas modifiées.",
            onDismiss = { deletePos = null },
            onConfirm = { scope.launch { container.portfolioRepository.deletePosition(p.ticker) }; deletePos = null },
        )
    }
    deleteTx?.let { t ->
        ConfirmDialog(
            title = "Supprimer cette ligne du journal ?",
            message = "La transaction sera effacée du journal. Les positions et liquidités ne sont pas recalculées automatiquement.",
            onDismiss = { deleteTx = null },
            onConfirm = { scope.launch { container.portfolioRepository.deleteTransaction(t.id) }; deleteTx = null },
        )
    }
}

@Composable
private fun RealPositionCard(v: PositionView, today: String, name: String, onOpen: () -> Unit, onSell: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    val p = v.position
    val cur = v.price ?: p.avgPrice
    val pnlPct = if (p.avgPrice > 0) (cur - p.avgPrice) / p.avgPrice * 100 else 0.0
    Card(Modifier.fillMaxWidth().clickable { onOpen() }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.SemiBold)
                    Text("${p.ticker} · Qté ${"%.0f".format(p.quantity)} · PRU ${"%.2f €".format(p.avgPrice)}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("%.2f €".format(cur))
                    Text("%+.1f %%".format(pnlPct), color = if (pnlPct >= 0) BullGreen else BearRed)
                }
            }
            StalePriceNote(v.priceDate, today)
            v.advice?.let { a ->
                val (label, color) = adviceLabel(a.action)
                Text("Conseil : $label", color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                adviceHint(a.action)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onSell, modifier = Modifier.weight(1f)) { Text("Vendre") }
                OutlinedButton(onClick = onEdit, modifier = Modifier.weight(1f)) { Icon(Icons.Filled.Edit, null); Text(" Modifier") }
                OutlinedButton(onClick = onDelete) { Icon(Icons.Filled.Delete, "Supprimer") }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Portefeuille test (paper trading)
// ---------------------------------------------------------------------------

@Composable
private fun TestPortfolio(container: AppContainer, nameOf: (String) -> String, onOpen: (String) -> Unit) {
    val paper = container.paperRepository
    val account by paper.observeAccount().collectAsState(initial = null)
    val positions by paper.observePositions().collectAsState(initial = emptyList())
    val trades by paper.observeTrades().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    val today = remember { parisToday() }
    val now = remember { LocalDateTime.now(ZoneId.of("Europe/Paris")) }

    val acc = account
    if (acc == null || !acc.enabled) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Mode test désactivé.", fontWeight = FontWeight.SemiBold)
            Text(
                "Active le portefeuille test dans l'onglet Réglages pour simuler des achats/ventes " +
                    "avec de l'argent fictif et suivre l'efficacité des signaux.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        return
    }

    val alertContext = LocalContext.current
    val enriched by produceState(initialValue = emptyMap<String, PriceInfo>(), positions) {
        val cfg = container.strategyRepository.activeConfig()
        val regime = container.marketScannerService.regimeFromCache()?.regime
        val map = mutableMapOf<String, PriceInfo>()
        positions.forEach { p ->
            val candles = container.marketRepository.refresh(p.ticker).getOrNull()
                ?: container.marketRepository.cachedCandles(p.ticker)
            val price = candles.lastOrNull()?.close ?: p.avgPrice
            val date = candles.lastOrNull()?.date
            val advice = if (candles.isNotEmpty()) PositionAlerts.adviceFor(
                container, p.ticker, p.avgPrice, candles, cfg, regime, p.openedDate, "test",
            ).also { PositionAlerts.notifyIfNew(alertContext, container, p.ticker, true, it, allowSell = true, allowTrim = true) } else null
            map[p.ticker] = PriceInfo(price, date, advice)
        }
        value = map
    }

    val invested = positions.sumOf { it.quantity * (enriched[it.ticker]?.price ?: it.avgPrice) }
    val equity = acc.cash + invested
    val returnPct = if (acc.initialCapital > 0) (equity - acc.initialCapital) / acc.initialCapital * 100 else 0.0

    var sellTarget by remember { mutableStateOf<PaperPositionEntity?>(null) }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Valeur totale (TEST)", style = MaterialTheme.typography.labelMedium)
                Text("%.2f €".format(equity), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("%+.2f € (%+.1f %%) vs capital de départ".format(equity - acc.initialCapital, returnPct),
                    color = if (returnPct >= 0) BullGreen else BearRed)
                HorizontalDivider()
                LineItem("Solde disponible (liquidités)", "%.2f €".format(acc.cash))
                LineItem("Investi (valeur des positions)", "%.2f €".format(invested))
                LineItem("Capital initial", "%.0f €".format(acc.initialCapital))
            }
        }

        // Diversification (§23-6) : poids par valeur et par secteur.
        DiversificationCard(remember(positions, enriched) {
            Diversification.warnings(
                positions.map { p ->
                    HoldingWeight(
                        p.ticker, nameOf(p.ticker),
                        p.quantity * (enriched[p.ticker]?.price ?: p.avgPrice),
                        container.marketScannerService.sectorOf(p.ticker),
                    )
                },
                equity,
            )
        })

        // Pilote automatique : rappel bien visible que les ordres de ce portefeuille partent seuls.
        val autoOn = remember { container.settings.autoPilotEnabled }
        if (autoOn) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Pilote automatique actif", fontWeight = FontWeight.SemiBold, color = BullGreen)
                    Text(
                        "Les achats et ventes de ce portefeuille test sont passés tout seuls en séance. Chaque ordre " +
                            "est notifié et noté « Pilote auto » dans le journal. Réglages → Pilote automatique pour l'arrêter.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        Text("Positions fictives", fontWeight = FontWeight.SemiBold)
        if (positions.isEmpty()) {
            Text("Aucune position ouverte. Achète depuis la fiche d'une valeur (onglets Idées ou Valeurs).",
                style = MaterialTheme.typography.bodySmall)
        } else positions.forEach { p ->
            PaperPositionCard(p, nameOf(p.ticker), today, enriched[p.ticker], onOpen = { onOpen(p.ticker) }, onSell = { sellTarget = p })
        }

        Text("Journal des opérations fictives", fontWeight = FontWeight.SemiBold)
        // PRU hors frais (comme le courtier simulé) ; les frais d'achat sont imputés aux ventes.
        val ledger = remember(trades) {
            TradeLedger.replay(
                trades.sortedWith(compareBy<PaperTradeEntity>({ it.createdAt }, { it.id }))
                    .map { LedgerTrade(it.id, it.ticker, it.type == "BUY", it.quantity, it.price, it.fees) },
                feesInPru = false,
            )
        }
        if (trades.isEmpty()) {
            Text("Aucune opération simulée pour l'instant.", style = MaterialTheme.typography.bodySmall)
        } else {
            RealizedSummaryCard(remember(ledger) { TradeLedger.summary(ledger.values) })
            trades.forEach { t ->
                val sub = buildString {
                    if (t.fees > 0.0) append("Frais ${"%.2f".format(t.fees)} €")
                    if (t.reason.isNotBlank()) {
                        if (isNotEmpty()) append(" · ")
                        append(t.reason)
                    }
                }
                JournalEntryCard(
                    key = "paper-${t.id}",
                    isBuy = t.type == "BUY",
                    title = "${if (t.type == "BUY") "▲ Achat" else "▼ Vente"} ${"%.0f".format(t.quantity)} ${nameOf(t.ticker)} · " +
                        "${"%.2f".format(t.price)} € · ${t.date}",
                    subtitle = sub,
                    detail = ledger[t.id],
                    quantity = t.quantity,
                    currentPrice = enriched[t.ticker]?.price,
                    stillHeld = positions.any { it.ticker == t.ticker },
                    feesInPru = false,
                    footer = { PendingOpenNote(t.date, t.createdAt, now) },
                )
            }
        }

        HorizontalDivider()
        Text(
            "Variation calculée d'une séance à l'autre (données journalières). Une position prise avant " +
                "l'ouverture se valorise à la prochaine séance. Frais de courtage simulés selon le profil " +
                "choisi dans les Réglages. Aucun argent réel, aucun lien avec Boursorama.",
            style = MaterialTheme.typography.labelSmall,
        )
    }

    sellTarget?.let { pos ->
        val price = enriched[pos.ticker]?.price ?: pos.avgPrice
        SellPaperDialog(
            ticker = pos.ticker,
            name = nameOf(pos.ticker),
            heldQty = pos.quantity,
            price = price,
            avgPrice = pos.avgPrice,
            feeProfile = container.settings.activeFeeProfile(),
            onDismiss = { sellTarget = null },
            onConfirm = { qty ->
                scope.launch { container.paperRepository.sellShares(pos.ticker, price, qty) }
                sellTarget = null
            },
        )
    }
}

@Composable
private fun PaperPositionCard(p: PaperPositionEntity, name: String, today: String, info: PriceInfo?, onOpen: () -> Unit, onSell: () -> Unit) {
    val current = info?.price ?: p.avgPrice
    val plPct = if (p.avgPrice > 0) (current - p.avgPrice) / p.avgPrice * 100 else 0.0
    Card(Modifier.fillMaxWidth().clickable { onOpen() }) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.SemiBold)
                    Text("${p.ticker} · Qté ${"%.0f".format(p.quantity)} · PRU ${"%.2f €".format(p.avgPrice)}", style = MaterialTheme.typography.bodySmall)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("%.2f €".format(current))
                    Text("%+.1f %%".format(plPct), color = if (plPct >= 0) BullGreen else BearRed)
                }
            }
            StalePriceNote(info?.date, today)
            info?.advice?.let { a ->
                val (label, color) = adviceLabel(a.action)
                Text("Conseil : $label", color = color, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                adviceHint(a.action)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            OutlinedButton(onClick = onSell, modifier = Modifier.fillMaxWidth()) { Text("Vendre") }
        }
    }
}

/** Avertit quand le cours affiché date d'une séance antérieure (position prise avant l'ouverture). */
@Composable
private fun StalePriceNote(priceDate: String?, today: String) {
    if (priceDate != null && priceDate < today) {
        Text(
            "Cours de clôture du $priceDate — valorisation mise à jour à la prochaine séance.",
            style = MaterialTheme.typography.labelSmall,
            color = AMBER,
        )
    }
}

/**
 * Indique qu'une opération passée **hors séance** sera prise en compte au prochain
 * fixing d'ouverture (un ordre saisi marché fermé s'exécute à l'ouverture, pas au
 * cours de la veille).
 */
@Composable
private fun PendingOpenNote(dateIso: String, createdAtMillis: Long?, now: LocalDateTime) {
    val pending = remember(dateIso, createdAtMillis, now) {
        runCatching {
            val d = LocalDate.parse(dateIso)
            val at = createdAtMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of("Europe/Paris")).toLocalDateTime() }
            MarketClock.pendingNextOpen(d, at, now)
        }.getOrNull()
    }
    pending?.let {
        Text(
            "Hors séance — effectif au prochain fixing d'ouverture (${"%02d/%02d à 9h00".format(it.dayOfMonth, it.monthValue)}).",
            style = MaterialTheme.typography.labelSmall,
            color = AMBER,
        )
    }
}

// ---------------------------------------------------------------------------
// Dialogues
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SellRealDialog(
    ticker: String,
    name: String,
    heldQty: Double,
    price: Double,
    avgPrice: Double,
    onDismiss: () -> Unit,
    cashKnown: Boolean = true,
    onConfirm: (qty: Double, price: Double, fees: Double, cashBefore: Double?) -> Unit,
) {
    val held = heldQty
    var cashText by remember { mutableStateOf("") }
    val cashBefore = cashText.replace(',', '.').toDoubleOrNull()
    var qtyText by remember { mutableStateOf("%.0f".format(held)) }
    var priceText by remember { mutableStateOf("%.2f".format(price)) }
    var feesText by remember { mutableStateOf("0") }
    val qty = (qtyText.toDoubleOrNull() ?: 0.0).coerceIn(0.0, held)
    val px = priceText.replace(',', '.').toDoubleOrNull() ?: price
    val fees = feesText.replace(',', '.').toDoubleOrNull() ?: 0.0
    val proceeds = qty * px - fees
    val costBasis = qty * avgPrice
    val margin = proceeds - costBasis
    val marginPct = if (costBasis > 0) margin / costBasis * 100 else 0.0

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { if (qty > 0) onConfirm(qty, px, fees, cashBefore) }, enabled = qty > 0) { Text("Vendre") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
        title = { Text("Vendre $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$ticker · détenu ${"%.0f".format(held)} · PRU ${"%.2f €".format(avgPrice)}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(qtyText, { qtyText = it.filter { c -> c.isDigit() } }, label = { Text("Quantité à vendre") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = false, onClick = { qtyText = "%.0f".format((held / 2).coerceAtLeast(1.0)) }, label = { Text("Moitié") })
                    FilterChip(selected = false, onClick = { qtyText = "%.0f".format(held) }, label = { Text("Tout") })
                }
                OutlinedTextField(priceText, { priceText = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, label = { Text("Prix de vente (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(feesText, { feesText = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, label = { Text("Frais réels (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                if (!cashKnown) CashStartField(cashText) { cashText = it }
                HorizontalDivider()
                LineItem("Produit net estimé", "%.2f €".format(proceeds))
                MarginLine(margin, marginPct)
                if (!cashKnown && cashBefore != null) LineItem("Liquidités après la vente", "%.2f €".format(cashBefore + proceeds))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SellPaperDialog(
    ticker: String,
    name: String,
    heldQty: Double,
    price: Double,
    avgPrice: Double,
    feeProfile: FeeProfile,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit,
) {
    val held = kotlin.math.floor(heldQty).toInt().coerceAtLeast(1)
    var qtyText by remember { mutableStateOf(held.toString()) }
    val qty = (qtyText.toIntOrNull() ?: 0).coerceIn(0, held)
    val gross = qty * price
    val fee = feeProfile.feeFor(gross)
    val net = gross - fee
    val costBasis = qty * avgPrice
    val margin = net - costBasis
    val marginPct = if (costBasis > 0) margin / costBasis * 100 else 0.0

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { if (qty > 0) onConfirm(qty) }, enabled = qty > 0) { Text("Vendre") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
        title = { Text("Vendre $name (test)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$ticker · détenu $held · PRU ${"%.2f €".format(avgPrice)} · cours ${"%.2f €".format(price)}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(qtyText, { qtyText = it.filter { c -> c.isDigit() } }, label = { Text("Quantité à vendre") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = false, onClick = { qtyText = (held / 2).coerceAtLeast(1).toString() }, label = { Text("Moitié") })
                    FilterChip(selected = false, onClick = { qtyText = held.toString() }, label = { Text("Tout") })
                }
                HorizontalDivider()
                LineItem("Montant brut", "%.2f €".format(gross))
                LineItem("Frais (${feeProfile.label})", "-%.2f €".format(fee))
                LineItem("Produit net estimé", "%.2f €".format(net))
                MarginLine(margin, marginPct)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditPositionDialog(
    position: PositionEntity,
    name: String,
    onDismiss: () -> Unit,
    onConfirm: (qty: Double, pru: Double) -> Unit,
) {
    var qtyText by remember { mutableStateOf("%.0f".format(position.quantity)) }
    var pruText by remember { mutableStateOf("%.2f".format(position.avgPrice)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onConfirm(qtyText.toDoubleOrNull() ?: position.quantity, pruText.replace(',', '.').toDoubleOrNull() ?: position.avgPrice)
            }) { Text("Enregistrer") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
        title = { Text("Corriger $name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Correction manuelle (n'affecte pas les liquidités).", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(qtyText, { qtyText = it.filter { c -> c.isDigit() } }, label = { Text("Quantité") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(pruText, { pruText = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, label = { Text("PRU (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AmountDialog(
    title: String,
    label: String,
    initial: String,
    helper: String,
    onDismiss: () -> Unit,
    onConfirm: (Double) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onConfirm(text.replace(',', '.').toDoubleOrNull() ?: 0.0) }) { Text("Enregistrer") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, label = { Text(label) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.fillMaxWidth())
                Text(helper, style = MaterialTheme.typography.bodySmall)
            }
        },
    )
}

@Composable
private fun ConfirmDialog(title: String, message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onConfirm) { Text("Confirmer") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
        title = { Text(title) },
        text = { Text(message) },
    )
}

// ---------------------------------------------------------------------------
// Ajout de transaction réelle (avec recherche de valeur)
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddTransactionDialog(
    container: AppContainer,
    cashKnown: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (ticker: String, type: String, qty: Double, price: Double, fees: Double, date: String, cashBefore: Double?) -> Unit,
) {
    var cashText by remember { mutableStateOf("") }
    var ticker by remember { mutableStateOf("") }
    var type by remember { mutableStateOf("BUY") }
    var qty by remember { mutableStateOf("") }
    var price by remember { mutableStateOf("") }
    var fees by remember { mutableStateOf("0") }
    var search by remember { mutableStateOf("") }
    val date = remember { LocalDate.now().toString() }

    val universe by produceState(initialValue = emptyList<UniverseEntry>()) {
        value = withContext(Dispatchers.IO) { container.universeProvider.load() }
    }
    val matches = remember(search, universe) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) emptyList()
        else universe.filter { it.name.lowercase().contains(q) || it.ticker.lowercase().contains(q) }.take(6)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                onConfirm(ticker, type, qty.toDoubleOrNull() ?: 0.0, price.replace(',', '.').toDoubleOrNull() ?: 0.0,
                    fees.replace(',', '.').toDoubleOrNull() ?: 0.0, date, cashText.replace(',', '.').toDoubleOrNull())
            }) { Text("Enregistrer") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
        title = { Text("Transaction") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = type == "BUY", onClick = { type = "BUY" }, label = { Text("Achat") })
                    FilterChip(selected = type == "SELL", onClick = { type = "SELL" }, label = { Text("Vente") })
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Rechercher une valeur (nom ou code)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (matches.isNotEmpty()) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 160.dp).verticalScroll(rememberScrollState())) {
                        matches.forEach { entry ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    ticker = entry.ticker
                                    search = entry.name
                                }.padding(vertical = 6.dp),
                            ) {
                                Column {
                                    Text(entry.name, style = MaterialTheme.typography.bodyMedium)
                                    Text(entry.ticker, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(ticker, { ticker = it }, label = { Text("Ticker (ex. AIR.PA)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(qty, { qty = it }, label = { Text("Quantité") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(price, { price = it }, label = { Text("Prix unitaire (€)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(fees, { fees = it }, label = { Text("Frais (€)") }, modifier = Modifier.fillMaxWidth())
                if (!cashKnown) CashStartField(cashText) { cashText = it }
            }
        },
    )
}

// ---------------------------------------------------------------------------
// Helpers partagés
// ---------------------------------------------------------------------------

/** Saisie du solde espèces de départ quand les liquidités ne sont pas encore suivies. */
@Composable
private fun CashStartField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, { onChange(it.filter { c -> c.isDigit() || c == '.' || c == ',' }) },
        label = { Text("Liquidités AVANT l'opération (€)") },
        supportingText = { Text("Facultatif. Ton solde espèces chez Boursorama avant cette opération : l'app le tiendra ensuite à jour.") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun LineItem(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

/** Ligne de plus/moins-value réalisée (frais déduits) par rapport au prix de revient. */
@Composable
internal fun MarginLine(margin: Double, marginPct: Double?, label: String = "Plus/moins-value") {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text("%+.2f €".format(margin) + (marginPct?.let { " (%+.1f %%)".format(it) } ?: ""), fontWeight = FontWeight.Bold, maxLines = 1,
            color = if (margin >= 0) BullGreen else BearRed)
    }
}

private fun priority(a: ExitAction?): Int = when (a) {
    ExitAction.SELL -> 0; ExitAction.TRIM -> 1; ExitAction.HOLD -> 2; null -> 3
}

private fun adviceLabel(a: ExitAction): Pair<String, Color> = when (a) {
    ExitAction.SELL -> "Vendre" to BearRed
    ExitAction.TRIM -> "Alléger" to AMBER
    ExitAction.HOLD -> "Conserver" to BullGreen
}

/** Explication concrète de chaque conseil (surtout « Alléger », souvent ambigu). */
private fun adviceHint(a: ExitAction): String? = when (a) {
    ExitAction.TRIM -> "Vends ~la moitié pour sécuriser une partie des gains ; garde le reste tant que la tendance reste porteuse, et envisage de renforcer si la valeur reflue puis repart."
    ExitAction.SELL -> "Solde la position : les conditions de sortie sont réunies."
    ExitAction.HOLD -> null
}
