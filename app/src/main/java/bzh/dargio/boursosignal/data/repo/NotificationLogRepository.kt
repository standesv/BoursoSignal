package bzh.dargio.boursosignal.data.repo

import bzh.dargio.boursosignal.data.local.NotificationLogDao
import bzh.dargio.boursosignal.data.local.NotificationLogEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Historique des notifications envoyées (écran Alertes). */
class NotificationLogRepository(private val dao: NotificationLogDao) {
    // Écriture en tâche de fond : la notification peut partir d'un écran (thread principal).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun observeAll(): Flow<List<NotificationLogEntity>> = dao.observeAll()

    fun record(kind: String, ticker: String?, title: String, body: String, route: String?) {
        scope.launch {
            runCatching {
                dao.insert(NotificationLogEntity(kind = kind, ticker = ticker, title = title, body = body, route = route))
                dao.prune(KEEP)
            }
        }
    }

    suspend fun delete(id: Long) = dao.delete(id)
    suspend fun clearAll() = dao.clearAll()

    companion object { const val KEEP = 300 }
}
