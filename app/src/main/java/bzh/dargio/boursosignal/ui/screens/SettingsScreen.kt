package bzh.dargio.boursosignal.ui.screens

import android.content.Intent
import android.os.Build
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import bzh.dargio.boursosignal.di.AppContainer
import bzh.dargio.boursosignal.domain.signals.FeeProfile
import bzh.dargio.boursosignal.domain.signals.Fees
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import bzh.dargio.boursosignal.work.ExactAlarms
import bzh.dargio.boursosignal.work.Notifications
import bzh.dargio.boursosignal.work.RefreshWorker
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(container: AppContainer, onBacktest: () -> Unit, onBilan: () -> Unit = {}) {
    val settings = container.settings
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var interval by remember { mutableStateOf(settings.refreshIntervalHours.toString()) }
    var notifications by remember { mutableStateOf(settings.notificationsEnabled) }
    var saved by remember { mutableStateOf(false) }

    // Planification des notifications.
    var daysMask by remember { mutableStateOf(settings.notifyDaysMask) }
    var startHour by remember { mutableStateOf(settings.notifyStartHour.toString()) }
    var endHour by remember { mutableStateOf(settings.notifyEndHour.toString()) }
    var scheduleSaved by remember { mutableStateOf(false) }

    // Mode test (paper trading).
    val paperAccount by container.paperRepository.observeAccount().collectAsState(initial = null)
    var capital by remember(paperAccount?.initialCapital) {
        mutableStateOf("%.0f".format(paperAccount?.initialCapital ?: 10_000.0))
    }
    var confirmReset by remember { mutableStateOf(false) }

    // Profils de frais (éditables).
    val profiles = remember { settings.allFeeProfiles() }
    var activeKey by remember { mutableStateOf(settings.paperFeeProfileKey) }
    val pctState = remember { mutableStateMapOf<String, String>().apply { profiles.forEach { put(it.key, trimNum(it.percent)) } } }
    val minState = remember { mutableStateMapOf<String, String>().apply { profiles.forEach { put(it.key, trimNum(it.minFee)) } } }
    var feesSaved by remember { mutableStateOf(false) }

    // Stratégie : stop-loss / take-profit éditables (chargés depuis la stratégie active).
    var stopLoss by remember { mutableStateOf("") }
    var takeProfit by remember { mutableStateOf("") }
    var strategyLoaded by remember { mutableStateOf(false) }
    var strategySaved by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val c = container.strategyRepository.activeConfig()
        stopLoss = c.stopLossPct?.let { trimNum(kotlin.math.abs(it) * 100) } ?: ""
        takeProfit = c.takeProfitPct?.let { trimNum(it * 100) } ?: ""
        strategyLoaded = true
    }

    // Vérification des notifications.
    var testMsg by remember { mutableStateOf<String?>(null) }

    // v3 : filtre PEA (§23-11) et alarmes exactes (§23-9).
    var peaOnly by remember { mutableStateOf(settings.peaOnly) }
    var exactAlarms by remember { mutableStateOf(ExactAlarms.canSchedule(context)) }
    @Suppress("DEPRECATION")
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exactAlarms = ExactAlarms.canSchedule(context)
                if (exactAlarms) ExactAlarms.scheduleNext(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Réglages") }) }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Source de cours", fontWeight = FontWeight.SemiBold)
            Text("Yahoo Finance (gratuit, couvre Euronext Paris). Aucune clé requise.", style = MaterialTheme.typography.bodyMedium)

            HorizontalDivider()
            Text("Backtest", fontWeight = FontWeight.SemiBold)
            Text(
                "Mesure ta stratégie sur tout l'univers : performance de la stratégie vs achat-conservation, " +
                    "valeur par valeur. Pour régler ta stratégie sur des faits plutôt qu'au feeling.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = onBacktest, modifier = Modifier.fillMaxWidth()) {
                Text("Tester la stratégie sur l'univers")
            }
            OutlinedButton(onClick = onBilan, modifier = Modifier.fillMaxWidth()) {
                Text("Bilan des conseils et de la semaine")
            }

            // ---- Idées : PEA (§23-11) ----
            HorizontalDivider()
            Text("Idées", fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Seulement les valeurs éligibles au PEA", modifier = Modifier.weight(1f))
                Switch(checked = peaOnly, onCheckedChange = { peaOnly = it; settings.peaOnly = it })
            }
            Text(
                "Les foncières SIIC (Gecina, Klépierre, Covivio, Icade, Unibail-Rodamco-Westfield, Altarea) ne " +
                    "sont pas éligibles au PEA. Mention indicative, à confirmer auprès de Boursorama avant d'acheter.",
                style = MaterialTheme.typography.bodySmall,
            )

            // ---- Stratégie : gestion du risque ----
            HorizontalDivider()
            Text("Stratégie : gestion du risque", fontWeight = FontWeight.SemiBold)
            Text(
                "Stop-loss : vente conseillée quand une position perd plus que ce seuil (par rapport à ton " +
                    "prix d'achat). Plus il est serré, plus l'alerte de vente arrive tôt. Take-profit : vente " +
                    "quand le gain atteint ce seuil ; laisse vide pour le désactiver et laisser courir les " +
                    "gains (sortie gérée par le stop suiveur). S'applique au réel et au test.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = stopLoss,
                    onValueChange = { stopLoss = it.filter { c -> c.isDigit() || c == '.' || c == ',' }; strategySaved = false },
                    label = { Text("Stop-loss (%)") },
                    placeholder = { Text("ex. 8") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = takeProfit,
                    onValueChange = { takeProfit = it.filter { c -> c.isDigit() || c == '.' || c == ',' }; strategySaved = false },
                    label = { Text("Take-profit (%)") },
                    placeholder = { Text("vide = off") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            Button(
                onClick = {
                    val sl = stopLoss.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }?.let { -it / 100.0 }
                    val tp = takeProfit.replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 }?.let { it / 100.0 }
                    scope.launch { container.strategyRepository.updateRisk(sl, tp) }
                    strategySaved = true
                },
                enabled = strategyLoaded,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Enregistrer la stratégie") }
            if (strategySaved) Text("Stratégie enregistrée — appliquée dès le prochain scan.", style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()
            Text("Rafraîchissement", fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = interval,
                onValueChange = { interval = it.filter { c -> c.isDigit() } },
                label = { Text("Intervalle (heures)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Notifications")
                Switch(checked = notifications, onCheckedChange = { notifications = it })
            }
            Button(
                onClick = {
                    settings.refreshIntervalHours = interval.toIntOrNull()?.coerceIn(1, 168) ?: 12
                    settings.notificationsEnabled = notifications
                    RefreshWorker.schedule(context, settings.refreshIntervalHours)
                    saved = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Enregistrer") }
            if (saved) Text("Réglages enregistrés.", style = MaterialTheme.typography.bodySmall)

            // ---- Planification des notifications ----
            HorizontalDivider()
            Text("Planification des notifications", fontWeight = FontWeight.SemiBold)
            Text(
                "Choisis les jours et la plage horaire où tu acceptes d'être notifié. Les signaux " +
                    "détectés en dehors sont reportés et délivrés au prochain créneau — rien n'est perdu.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("L", "M", "M", "J", "V", "S", "D").forEachIndexed { idx, lbl ->
                    val bit = 1 shl idx
                    FilterChip(
                        selected = daysMask and bit != 0,
                        onClick = { daysMask = daysMask xor bit },
                        label = { Text(lbl) },
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = startHour,
                    onValueChange = { startHour = it.filter { c -> c.isDigit() }.take(2) },
                    label = { Text("Début (h)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = endHour,
                    onValueChange = { endHour = it.filter { c -> c.isDigit() }.take(2) },
                    label = { Text("Fin (h)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
            Button(
                onClick = {
                    settings.notifyDaysMask = daysMask
                    settings.notifyStartHour = startHour.toIntOrNull()?.coerceIn(0, 23) ?: 9
                    settings.notifyEndHour = endHour.toIntOrNull()?.coerceIn(0, 24) ?: 20
                    RefreshWorker.scheduleNotify(context, settings.notifyStartHour)
                    scheduleSaved = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Enregistrer la planification") }
            if (scheduleSaved) Text("Planification enregistrée. Notifications ${settings.notifyStartHour}h–${settings.notifyEndHour}h.", style = MaterialTheme.typography.bodySmall)

            // ---- Notifications en arrière-plan ----
            HorizontalDivider()
            Text("Notifications en arrière-plan", fontWeight = FontWeight.SemiBold)
            Text(
                "Pour recevoir les alertes même quand l'app est fermée, autorise son exécution en " +
                    "arrière-plan. Android bride sinon les vérifications quand le téléphone est en veille.",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(
                onClick = {
                    val intent = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(Uri.parse("package:${context.packageName}"))
                    val ok = runCatching { context.startActivity(intent) }.isSuccess
                    if (!ok) runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Autoriser l'exécution en arrière-plan") }
            OutlinedButton(
                onClick = {
                    testMsg = if (Notifications.notifyTest(context)) "Notification de test envoyée — vérifie qu'elle est apparue."
                    else "Notifications non autorisées : active-les pour BoursoSignal dans les réglages Android."
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Tester les notifications") }
            testMsg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            // Alarmes exactes (§23-9) : réveil du téléphone toutes les 15 min pendant la séance.
            Text(
                if (exactAlarms) "Réveils exacts en séance : activés (vérification toutes les 15 min, même téléphone en veille)."
                else "Réveils exacts en séance : non autorisés. Autorise-les pour être prévenu à temps même quand le téléphone est en veille.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (!exactAlarms && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}"))
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Autoriser les alarmes exactes") }
            }
            Text(
                "Dernière vérification en arrière-plan : ${formatScan(settings.lastScanAt)}. Pendant la séance " +
                    "(lun–ven, 9h–17h45), tes positions sont vérifiées toutes les 15 min environ ; analyse " +
                    "complète vers 9h10 et 17h40. Si le téléphone est en veille profonde, Android peut " +
                    "retarder ces vérifications : autorise l'exécution en arrière-plan ci-dessus. " +
                    "Un conseil de vente est notifié dès sa détection, même hors de ta plage (mais jamais la nuit), " +
                    "une seule fois. L'app ne passe jamais d'ordre à ta place (ni achat ni vente), en réel comme en test. Appuie sur une notification pour ouvrir directement la fiche de la valeur.",
                style = MaterialTheme.typography.bodySmall,
            )

            // ---- Mode test ----
            HorizontalDivider()
            Text("Mode test (portefeuille fictif)", fontWeight = FontWeight.SemiBold)
            Text(
                "Teste l'efficacité des signaux avec de l'argent fictif, sans aucun risque. Par défaut, l'app " +
                    "te notifie (achat, « Vendre », « Alléger ») et c'est toi qui achètes ou vends, depuis la fiche " +
                    "de la valeur ou l'onglet Portefeuille. Le pilote automatique ci-dessous peut le faire à ta place, " +
                    "uniquement sur ce portefeuille test.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Activer le portefeuille test")
                Switch(
                    checked = paperAccount?.enabled == true,
                    onCheckedChange = { on ->
                        scope.launch {
                            if (on) {
                                if (paperAccount == null) {
                                    container.paperRepository.activate(capital.toDoubleOrNull()?.coerceAtLeast(100.0) ?: 10_000.0)
                                } else {
                                    container.paperRepository.setEnabled(true)
                                }
                            } else {
                                container.paperRepository.setEnabled(false)
                            }
                        }
                    },
                )
            }
            OutlinedTextField(
                value = capital,
                onValueChange = { capital = it.filter { c -> c.isDigit() } },
                label = { Text("Capital de départ (€)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = { confirmReset = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Réinitialiser le portefeuille test")
            }
            paperAccount?.let { acc ->
                Text(
                    if (acc.enabled) "Actif depuis le ${acc.startDate}." else "Portefeuille test désactivé.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            // ---- Pilote automatique (test uniquement) ----
            HorizontalDivider()
            AutoPilotSettings(container, paperEnabled = paperAccount?.enabled == true)

            // ---- Frais de courtage simulés ----
            HorizontalDivider()
            Text("Frais de courtage (simulation)", fontWeight = FontWeight.SemiBold)
            Text(
                "Appliqués aux ordres fictifs (achat et vente) pour refléter la tarification " +
                    "Boursorama. Modèle simplifié : frais = max(minimum, pourcentage × montant). " +
                    "Modifiable ci-dessous.",
                style = MaterialTheme.typography.bodyMedium,
            )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                profiles.forEachIndexed { index, p ->
                    SegmentedButton(
                        selected = activeKey == p.key,
                        onClick = { activeKey = p.key },
                        shape = SegmentedButtonDefaults.itemShape(index, profiles.size),
                    ) { Text(Fees.byKey(p.key).label) }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = pctState[activeKey].orEmpty(),
                    onValueChange = { pctState[activeKey] = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                    label = { Text("Pourcentage (%)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = minState[activeKey].orEmpty(),
                    onValueChange = { minState[activeKey] = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
                    label = { Text("Frais min. (€)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
            }
            Button(
                onClick = {
                    profiles.forEach { p ->
                        val pct = pctState[p.key]?.replace(',', '.')?.toDoubleOrNull() ?: p.percent
                        val min = minState[p.key]?.replace(',', '.')?.toDoubleOrNull() ?: p.minFee
                        settings.saveFeeProfile(FeeProfile(p.key, Fees.byKey(p.key).label, pct.coerceAtLeast(0.0), min.coerceAtLeast(0.0)))
                    }
                    settings.paperFeeProfileKey = activeKey
                    feesSaved = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Enregistrer les frais") }
            if (feesSaved) Text("Profil actif : ${Fees.byKey(activeKey).label}. Frais enregistrés.", style = MaterialTheme.typography.bodySmall)

            HorizontalDivider()
            Text("Avertissement", fontWeight = FontWeight.SemiBold)
            Text(
                "Outil personnel d'aide à la décision. Les signaux reposent sur des indicateurs " +
                    "techniques et ne constituent pas un conseil en investissement. Investir comporte un " +
                    "risque de perte en capital. Les ordres restent à passer manuellement dans Boursorama.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { container.paperRepository.reset(capital.toDoubleOrNull()?.coerceAtLeast(100.0) ?: 10_000.0) }
                    confirmReset = false
                }) { Text("Réinitialiser") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Annuler") } },
            title = { Text("Réinitialiser le portefeuille test ?") },
            text = { Text("Les positions et le journal fictifs seront effacés, et le portefeuille repartira du capital indiqué.") },
        )
    }
}

/** Date/heure lisible du dernier scan (epoch ms). */
private fun formatScan(epochMs: Long): String {
    if (epochMs <= 0L) return "pas encore"
    val dt = java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.of("Europe/Paris"))
    return java.time.format.DateTimeFormatter.ofPattern("dd/MM 'à' HH'h'mm").format(dt)
}

/** Formate un nombre sans décimales superflues (0.60 → "0.6", 1.99 → "1.99"). */
private fun trimNum(v: Double): String {
    val s = "%.2f".format(v).replace(',', '.')
    return s.trimEnd('0').trimEnd('.')
}
