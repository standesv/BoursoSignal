package bzh.dargio.boursosignal.work

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import bzh.dargio.boursosignal.BoursoSignalApp
import bzh.dargio.boursosignal.MainActivity
import bzh.dargio.boursosignal.R
import bzh.dargio.boursosignal.domain.signals.SignalType

/** Notifications locales des signaux et conseils (§10). Aucun serveur push requis. */
object Notifications {

    private const val CHANNEL_ID = "signals"

    /** Extra de l'intent : valeur dont la fiche doit s'ouvrir à l'appui sur la notification. */
    const val EXTRA_TICKER = "bzh.dargio.boursosignal.extra.TICKER"

    /** Extra de l'intent : écran à ouvrir (ex. « bilan »). */
    const val EXTRA_ROUTE = "bzh.dargio.boursosignal.extra.ROUTE"

    /** Canal dédié aux ordres du pilote automatique : réglable à part dans Android. */
    private const val AUTO_CHANNEL_ID = "autopilot"

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "Signaux de marché", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "Alertes d'achat, de vente, d'allègement et conseils sur vos positions" }
        manager.createNotificationChannel(channel)
        val auto = NotificationChannel(AUTO_CHANNEL_ID, "Pilote automatique (test)", NotificationManager.IMPORTANCE_HIGH)
            .apply { description = "Ordres fictifs passés automatiquement sur le portefeuille test, et bilan du soir" }
        manager.createNotificationChannel(auto)
    }

    /**
     * Signal d'achat / de vente sur une valeur suivie. Appui → fiche de la valeur.
     * @param where portefeuille concerné (« Réel », « Test », « Réel + Test ») si la valeur est détenue.
     */
    fun notifySignal(context: Context, id: Int, ticker: String, name: String, type: SignalType, reasons: String, where: String? = null) {
        val sens = if (type == SignalType.BUY) "Achat" else "Vente"
        push(context, id, prefix(where) + "Signal d'${sens.lowercase()} · $name", "$reasons. Appuie pour ouvrir la fiche.", ticker)
    }

    /** « Réel · » / « Test · » en tête de titre : visible même quand Android tronque la notification. */
    private fun prefix(where: String?): String = if (where.isNullOrBlank()) "" else "$where · "

    /** Libellé du portefeuille concerné par un conseil. */
    fun portfolioLabel(isTest: Boolean): String = if (isTest) "Test" else "Réel"

    /** Conseil de vente sur une position détenue (réelle ou test). Appui → fiche de la valeur. */
    fun notifyExit(context: Context, id: Int, ticker: String, name: String, reason: String, isTest: Boolean) {
        val hint = if (isTest) "" else " Déjà vendu chez ton courtier ? Enregistre la vente dans le Portefeuille pour arrêter cette alerte."
        push(context, id, prefix(portfolioLabel(isTest)) + "Vendre $name ?",
            "$reason. Appuie pour ouvrir la fiche et vendre.$hint", ticker, kind = "SELL")
    }

    /** Conseil d'allègement (prendre une partie des gains). Appui → fiche de la valeur. */
    fun notifyTrim(context: Context, id: Int, ticker: String, name: String, reason: String, isTest: Boolean) {
        push(context, id, prefix(portfolioLabel(isTest)) + "Alléger $name ?",
            "$reason : vends ~la moitié pour sécuriser une partie des gains. Appuie pour ouvrir la fiche.", ticker, kind = "TRIM")
    }

    /**
     * Ordre passé par le pilote automatique (portefeuille test). [silent] : notifications
     * coupées dans les Réglages, l'ordre est seulement gardé dans l'écran Alertes.
     */
    fun notifyAuto(context: Context, ticker: String, name: String, kind: String, qty: Int, body: String, silent: Boolean) {
        val verb = when (kind) { "AUTO_BUY" -> "acheté"; "AUTO_TRIM" -> "allégé"; else -> "vendu" }
        val title = "Test · Pilote auto : $verb $qty $name"
        val text = "$body Appuie pour ouvrir la fiche."
        // Un identifiant par valeur ET par type d'ordre : un allègement puis une vente le même
        // jour restent deux notifications distinctes.
        val id = 960000 + ((ticker + kind).hashCode() and 0x7fffffff) % 30000
        if (silent) logOnly(context, kind, ticker, title, text, null)
        else push(context, id, title, text, ticker, kind = kind, channel = AUTO_CHANNEL_ID)
    }

    /** Bilan du soir du pilote automatique. Appui → portefeuille test. */
    fun notifyAutoRecap(context: Context, title: String, body: String, silent: Boolean) {
        if (silent) logOnly(context, "AUTO_RECAP", null, title, body, ROUTE_PORTFOLIO_TEST)
        else push(context, 959999, title, body, route = ROUTE_PORTFOLIO_TEST, kind = "AUTO_RECAP", channel = AUTO_CHANNEL_ID)
    }

    /** Écran ouvert par l'appui sur le bilan du pilote. */
    const val ROUTE_PORTFOLIO_TEST = "portfolio_test"

    private fun logOnly(context: Context, kind: String, ticker: String?, title: String, body: String, route: String?) {
        runCatching {
            (context.applicationContext as? BoursoSignalApp)?.container?.notificationLogRepository
                ?.record(kind, ticker, title, logText(body), route)
        }
    }

    /** Retire de la barre de notifications les conseils Vendre / Alléger d'une position soldée. */
    fun cancelExit(context: Context, ticker: String, isTest: Boolean) {
        val base = (ticker.hashCode() and 0xffff) + (if (isTest) 10 else 0)
        runCatching { NotificationManagerCompat.from(context).apply { cancel(base + 1); cancel(base + 4) } }
    }

    /** Alerte de prix franchie (§23-5). Appui → fiche de la valeur. */
    fun notifyPriceAlert(context: Context, alertId: Long, ticker: String, name: String, above: Boolean, level: Double, price: Double) {
        val sens = if (above) "au-dessus de" else "en dessous de"
        push(context, 980000 + (alertId % 9999).toInt(), "Alerte de prix · $name",
            "Le cours est passé $sens ${eur(level)} (cours ${eur(price)}). Appuie pour ouvrir la fiche.", ticker, kind = "PRICE")
    }

    /** Publication de résultats proche sur une position détenue (§23-4). */
    fun notifyEarnings(context: Context, ticker: String, name: String, isoDate: String, where: String? = null) {
        push(context, (ticker.hashCode() and 0xffff) + 20, prefix(where) + "Résultats de $name le ${frDate(isoDate)}",
            "Publication proche : forte volatilité possible. Vérifie ta position et ton stop. Appuie pour ouvrir la fiche.", ticker, kind = "EARNINGS")
    }

    /** Bilan du vendredi (§23-8). Appui → écran Bilan. */
    fun notifyWeekly(context: Context, body: String) {
        push(context, 990003, "Bilan de la semaine", body, route = "bilan", kind = "WEEKLY")
    }

    /** Texte de l'historique : sans l'invitation « appuie pour ouvrir… » propre à la notification. */
    internal fun logText(body: String): String =
        body.replace(Regex("\\s*(—\\s*)?[Aa]ppuie pour ouvrir[^.]*\\.?"), "").replace(Regex("\\s+"), " ").trim()

    private fun eur(v: Double): String = String.format(java.util.Locale.FRANCE, "%.2f €", v)

    private fun frDate(iso: String): String =
        runCatching { java.time.LocalDate.parse(iso).let { "%02d/%02d".format(it.dayOfMonth, it.monthValue) } }.getOrDefault(iso)

    /** Changement de météo du marché (CAC 40). */
    fun notifyMarket(context: Context, title: String, body: String) {
        push(context, 990002, title, body, kind = "MARKET")
    }

    /** Notification de test (bouton Réglages). Renvoie false si la permission manque. */
    fun notifyTest(context: Context): Boolean =
        push(context, 990001, "Test de notification ✅", "Si tu vois ceci, les alertes BoursoSignal fonctionnent.")

    /**
     * @param kind type d'alerte à garder dans l'écran Alertes (null = pas d'historique :
     *   test de notification, ou signal de watchlist déjà enregistré par ailleurs).
     *   L'historique est écrit même si la permission de notifier manque.
     */
    private fun push(
        context: Context, id: Int, title: String, body: String,
        ticker: String? = null, route: String? = null, kind: String? = null, channel: String = CHANNEL_ID,
    ): Boolean {
        if (kind != null) runCatching {
            (context.applicationContext as? BoursoSignalApp)?.container?.notificationLogRepository
                ?.record(kind, ticker, title, logText(body), route)
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        // Appui : ouvre l'app, directement sur la fiche de la valeur si elle est connue.
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (ticker != null) putExtra(EXTRA_TICKER, ticker)
            if (route != null) putExtra(EXTRA_ROUTE, route)
        }
        val tap = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(id, notification)
        return true
    }
}
