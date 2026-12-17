package bzh.dargio.boursosignal.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/**
 * Trace de chaque notification envoyée (conseils sur positions, alertes de prix,
 * résultats, météo du marché, bilan), affichée dans l'écran Alertes.
 * kind = "SELL" | "TRIM" | "PRICE" | "EARNINGS" | "MARKET" | "WEEKLY" | "AUTO_BUY" | "AUTO_TRIM" | "AUTO_SELL".
 */
@Entity(tableName = "notification_log")
data class NotificationLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val kind: String,
    val ticker: String?,
    val title: String,
    val body: String,
    val route: String?,
    val createdAt: Long = System.currentTimeMillis(),
)

@Dao
interface NotificationLogDao {
    @Insert
    suspend fun insert(entry: NotificationLogEntity): Long

    @Query("SELECT * FROM notification_log ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<NotificationLogEntity>>

    @Query("DELETE FROM notification_log WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM notification_log")
    suspend fun clearAll()

    /** Ne garde que les [keep] entrées les plus récentes. */
    @Query("DELETE FROM notification_log WHERE id NOT IN (SELECT id FROM notification_log ORDER BY createdAt DESC LIMIT :keep)")
    suspend fun prune(keep: Int)
}

/** v6 : historique des notifications dans l'écran Alertes (données existantes conservées). */
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `notification_log` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `kind` TEXT NOT NULL, `ticker` TEXT, " +
                "`title` TEXT NOT NULL, `body` TEXT NOT NULL, `route` TEXT, `createdAt` INTEGER NOT NULL)"
        )
    }
}
