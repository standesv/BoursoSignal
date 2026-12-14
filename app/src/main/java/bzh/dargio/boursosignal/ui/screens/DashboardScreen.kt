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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.domain.signals.Analyzer
import bzh.dargio.boursosignal.domain.signals.BuyRationale
import bzh.dargio.boursosignal.domain.signals.ExitAdvice
import bzh.dargio.boursosignal.domain.signals.ExitAdvisor
import bzh.dargio.boursosignal.domain.signals.NewsSentiment
import bzh.dargio.boursosignal.domain.signals.Opportunity
import bzh.dargio.boursosignal.domain.signals.RecoTone
import bzh.dargio.boursosignal.domain.signals.Recommender
import bzh.dargio.boursosignal.domain.signals.Regime
import bzh.dargio.boursosignal.domain.signals.RegimeReading
import bzh.dargio.boursosignal.domain.signals.RiskLevel
import bzh.dargio.boursosignal.domain.signals.Stance
import bzh.dargio.boursosignal.domain.signals.TradePlanner
import bzh.dargio.boursosignal.ui.theme.BearRed
import bzh.dargio.boursosignal.ui.theme.BullGreen
import bzh.dargio.boursosignal.work.PortfolioSnapshot
import bzh.dargio.boursosignal.work.PortfolioSnapshots
import bzh.dargio.boursosignal.work.PositionAlerts
import bzh.dargio.boursosignal.widget.WidgetSnapshot

private val AMBER = Color(0xFFF59E0B)
private val GREY = Color(0xFF6B7280)

/** Détention d'une valeur, réelle ou fictive (mode test). */
private data class HeldInfo(val avgPrice: Double, val source: String, val entryDate: String? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    container: AppContainer,
    onOpen: (String) -> Unit,
    onPaper: () -> Unit,
    onSearch: () -> Unit,
    onBilan: () -> Unit = {},
) {
    val scanner = container.marketScannerService
    val opportunities by scanner.opportunities.collectAsState()
    val scanning by scanner.scanning.collectAsState()
    val regimeReading by scanner.regime.collectAsState()
    val realPositions by container.portfolioRepository.observePositions().collectAsState(initial = emptyList())
    val paperPositions by container.paperRepository.observePositions().collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var added by remember { mutableStateOf(setOf<String>()) }

    val widgetContext = LocalContext.current
    LaunchedEffect(Unit) {
        runCatching { WidgetSnapshot.refresh(widgetContext, container, null) }
        if (scanner.regime.value == null) scanner.regimeFromCache()
        if (opportunities.isEmpty() && !scanning) scanner.scan()
    }

    // Valeurs détenues, réelles OU fictives. Le réel l'emporte si détenu dans les deux.
    val heldByTicker = remember(realPositions, paperPositions) {
        val m = HashMap<String, HeldInfo>()
        paperPositions.forEach { m[it.ticker] = HeldInfo(it.avgPrice, "test", it.openedDate) }
        realPositions.forEach { m[it.ticker] = HeldInfo(it.avgPrice, "réel") }
        m
    }

    // Pour les valeurs détenues (réel ou test), conseil de gestion de position
    // (conserver/alléger/vendre) afin que l'avis des Idées soit cohérent avec le
    // portefeuille. Seules les valeurs détenues entraînent un calcul.
    // Plan chiffré (§23-3) : capital du portefeuille test (ou réel) pour la quantité conseillée.
    val sizingSnapshot by produceState<PortfolioSnapshot?>(initialValue = null, paperPositions, realPositions) {
        value = PortfolioSnapshots.test(container) ?: PortfolioSnapshots.real(container)
    }
    // Idées : filtre « éligibles PEA » (§23-11).
    val peaOnly = remember { container.settings.peaOnly }
    val shownOpportunities = remember(opportunities, peaOnly) {
        if (peaOnly) opportunities.filter { scanner.isPea(it.ticker) != false } else opportunities
    }

    val alertContext = LocalContext.current
    val exitByTicker by produceState(initialValue = emptyMap<String, ExitAdvice>(), opportunities, realPositions, paperPositions, regimeReading) {
        if (heldByTicker.isEmpty()) { value = emptyMap(); return@produceState }
        val cfg = container.strategyRepository.activeConfig()
        val map = mutableMapOf<String, ExitAdvice>()
        opportunities.forEach { opp ->
            val held = heldByTicker[opp.ticker] ?: return@forEach
            val candles = container.marketRepository.cachedCandles(opp.ticker)
                .ifEmpty { container.marketRepository.refresh(opp.ticker).getOrNull() ?: emptyList() }
            if (candles.isNotEmpty()) {
                val entryDate = held.entryDate ?: container.portfolioRepository.entryDate(opp.ticker)
                val advice = PositionAlerts.adviceFor(
                    container, opp.ticker, held.avgPrice, candles, cfg, regimeReading?.regime, entryDate,
                    if (held.source == "test") "test" else "reel",
                )
                // Ce qui est affiché est aussi notifié (une seule fois par changement d'avis).
                PositionAlerts.notifyIfNew(alertContext, container, opp.ticker, held.source == "test", advice,
                    allowSell = true, allowTrim = true)
                map[opp.ticker] = advice
            }
        }
        value = map
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Idées du jour") },
                actions = {
                    IconButton(onClick = onBilan) { Icon(Icons.Filled.Assessment, "Bilan des conseils") }
                    IconButton(onClick = onSearch) { Icon(Icons.Filled.Search, "Rechercher une valeur") }
                    IconButton(onClick = { scope.launch { scanner.scan() } }) { Icon(Icons.Filled.Refresh, "Relancer le scan") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth())
            regimeReading?.let { MarketRegimeBanner(it) }

            Card(Modifier.fillMaxWidth().padding(12.dp).clickable { onPaper() }) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Science, contentDescription = null)
                    Column {
                        Text("Portefeuille test", fontWeight = FontWeight.SemiBold)
                        Text("Suis tes positions fictives dans l'onglet Portefeuille (section Test).", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            when {
                opportunities.isEmpty() && scanning ->
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Text("Analyse de l'univers Euronext Paris…", style = MaterialTheme.typography.bodySmall)
                    }

                opportunities.isEmpty() ->
                    Text("Aucune opportunité pour l'instant. Relance le scan avec l'icône ↻.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)

                else -> LazyColumn(modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(shownOpportunities, key = { it.ticker }) { opp ->
                        val displayName = scanner.displayName(opp.ticker)
                        OpportunityCard(
                            opp = opp,
                            name = displayName,
                            held = heldByTicker[opp.ticker],
                            exit = exitByTicker[opp.ticker],
                            isAdded = opp.ticker in added,
                            onOpen = { onOpen(opp.ticker) },
                            onAdd = { scope.launch { container.watchlistRepository.add(opp.ticker, displayName); added = added + opp.ticker } },
                            peaSector = peaSectorText(scanner.isPea(opp.ticker), scanner.sectorOf(opp.ticker)),
                            planText = planLine(opp, heldByTicker[opp.ticker] != null, sizingSnapshot),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OpportunityCard(
    opp: Opportunity,
    name: String,
    held: HeldInfo?,
    exit: ExitAdvice?,
    isAdded: Boolean,
    onOpen: () -> Unit,
    onAdd: () -> Unit,
    peaSector: String = "",
    planText: String? = null,
) {
    val reco = Recommender.of(opp.stance, exit)
    val color = toneColor(reco.tone)

    val explanation = when {
        reco.note != null -> reco.note!!
        opp.stance == Stance.BUY || opp.stance == Stance.WATCH -> BuyRationale.whyBuy(name, opp, NewsSentiment.NEUTRAL)
        else -> opp.reasons.firstOrNull() ?: ""
    }

    Card(Modifier.fillMaxWidth().clickable { onOpen() }) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.SemiBold)
                // Le conseil a sa propre ligne : un libellé long (« Alléger fortement… ») ne doit
                // plus écraser la colonne du nom.
                Text(reco.label, color = color, fontWeight = FontWeight.Bold)
                Text("${opp.ticker} · Risque ${Analyzer.riskLabel(opp.risk)}", style = MaterialTheme.typography.labelSmall, color = riskColor(opp.risk))
                if (peaSector.isNotBlank()) Text(peaSector, style = MaterialTheme.typography.labelSmall, color = GREY)
                if (held != null) {
                    val plPct = if (held.avgPrice > 0) (opp.price - held.avgPrice) / held.avgPrice * 100.0 else 0.0
                    Text(
                        "Déjà en portefeuille (${held.source}) · PRU ${"%.2f €".format(held.avgPrice)} · ${"%+.1f %%".format(plPct)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (plPct >= 0) BullGreen else BearRed,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (explanation.isNotBlank()) Text(explanation, style = MaterialTheme.typography.bodySmall)
                if (planText != null) Text(planText, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("%.2f €".format(opp.price), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1)
                IconButton(onClick = onAdd) {
                    if (isAdded) Icon(Icons.Filled.Check, "Suivie") else Icon(Icons.Filled.Add, "Suivre cette valeur")
                }
            }
        }
    }
}

private fun toneColor(tone: RecoTone): Color = when (tone) {
    RecoTone.POSITIVE -> BullGreen
    RecoTone.CAUTION -> AMBER
    RecoTone.NEGATIVE -> BearRed
    RecoTone.NEUTRAL -> GREY
}

private fun riskColor(r: RiskLevel): Color = when (r) {
    RiskLevel.LOW -> BullGreen; RiskLevel.MEDIUM -> AMBER; RiskLevel.HIGH -> BearRed
}

/** Bandeau « météo du marché » (CAC 40) : explique pourquoi les achats sont actifs, restreints ou suspendus. */
@Composable
private fun MarketRegimeBanner(reading: RegimeReading) {
    val color = when (reading.regime) {
        Regime.RISK_ON -> BullGreen
        Regime.CAUTION -> AMBER
        Regime.RISK_OFF -> BearRed
    }
    val implication = when (reading.regime) {
        Regime.RISK_ON -> "Les signaux d'achat sont actifs."
        Regime.CAUTION -> "Prudence : seuls les achats les plus solides restent proposés."
        Regime.RISK_OFF -> "Nouveaux achats suspendus. Je surveille tes positions et te préviens s'il faut alléger ou vendre."
    }
    Card(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 12.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("● ${reading.label} (CAC 40)", color = color, fontWeight = FontWeight.SemiBold)
            Text(implication, style = MaterialTheme.typography.bodySmall)
            reading.reasons.take(3).forEach { Text("· $it", style = MaterialTheme.typography.bodySmall, color = GREY) }
        }
    }
}

/** Résumé du plan chiffré pour une idée d'achat non détenue (§23-3). */
private fun planLine(opp: Opportunity, held: Boolean, snapshot: PortfolioSnapshot?): String? {
    val plan = opp.plan ?: return null
    if (opp.stance != Stance.BUY || held) return null
    val size = snapshot?.let { TradePlanner.size(plan, it.total, it.cash) }
    val qty = size?.quantity?.takeIf { it > 0 }?.let { " · Qté conseillée : $it" } ?: ""
    return "Stop ${eur(plan.stop)} · Objectif ${eur(plan.target)} · Gain/risque " +
        String.format(java.util.Locale.FRANCE, "%.1f", plan.rewardRisk) + qty
}
