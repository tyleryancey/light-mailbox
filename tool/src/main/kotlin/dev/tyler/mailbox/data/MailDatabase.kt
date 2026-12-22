package dev.tyler.mailbox.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Relation
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import java.time.Instant
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "account", indices = [Index("provider", "address", unique = true)])
internal class AccountEntity(@Embedded val head: AccountHead, @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val secret: ByteArray) {
    @PrimaryKey(autoGenerate = true)
    var id: Long = 0
}

/** All of an account but its password. */
internal data class AccountHead(
    val provider: Provider,
    @ColumnInfo(collate = ColumnInfo.NOCASE) val address: String,
    val loginName: String?,
    val archive: String?,
    val trash: String?,
    val canArchive: Boolean,
    val canTrash: Boolean,
    val uidValidity: Long?,
    val depth: Int,
    val isEnd: Boolean,
    val lastCheckedAt: Instant?,
    val problem: Problem?,
    val words: String?,
    val changeRefused: Boolean,
)

internal class AccountUpdate(val id: Long, @Embedded val head: AccountHead)

private const val ACCOUNT = "accountId"

@Entity(
    tableName = "message", primaryKeys = [ACCOUNT, "uid"],
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = [ACCOUNT], onDelete = ForeignKey.CASCADE)],
)
internal class MessageEntity(@Embedded val head: MessageHead, @ColumnInfo(defaultValue = "") val text: String)

/** All of a message but its text, which only an open message needs. */
internal data class MessageHead(
    val accountId: Long,
    val uid: Long,
    val sender: String,
    val address: String,
    val subject: String,
    val receivedAt: Instant?,
    val seen: Boolean,
    val flagged: Boolean,
    val readable: Boolean,
    val body: BodyState,
    val cut: Boolean,
    val attachments: Int,
    @ColumnInfo(defaultValue = "0") val reader: Int,
    @ColumnInfo(defaultValue = "") val files: String,
)

@Entity(
    tableName = "pending_op", indices = [Index(ACCOUNT)],
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = [ACCOUNT], onDelete = ForeignKey.CASCADE)],
)
internal data class OpEntity(
    /** The order the changes were made in. */
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: Long,
    val uid: Long,
    val uidValidity: Long,
    val change: Change,
    val createdAt: Instant,
    val dueAt: Instant,
)

internal class MailboxRows(
    @Embedded val account: AccountUpdate,
    @Relation(entity = MessageEntity::class, parentColumn = "id", entityColumn = ACCOUNT) val messages: List<MessageHead>,
    @Relation(parentColumn = "id", entityColumn = ACCOUNT) val queue: List<OpEntity>,
)

internal class Times {
    @TypeConverter fun toMillis(at: Instant?): Long? = at?.toEpochMilli()
    @TypeConverter fun fromMillis(at: Long?): Instant? = at?.let(Instant::ofEpochMilli)
}

private const val HEADS = "SELECT id, provider, address, loginName, archive, trash, canArchive, canTrash, uidValidity, depth, isEnd, lastCheckedAt, problem, words, changeRefused FROM account"

@Dao
internal interface MailDao {
    @Transaction @Query("$HEADS ORDER BY id")
    fun watch(): Flow<List<MailboxRows>>

    @Transaction @Query("$HEADS ORDER BY id")
    suspend fun readAll(): List<MailboxRows>

    @Transaction @Query("$HEADS WHERE id = :id")
    suspend fun read(id: Long): MailboxRows?

    @Query("SELECT text FROM message WHERE accountId = :id AND uid = :uid AND body = 'READY'")
    suspend fun text(id: Long, uid: Long): String?

    @Query("SELECT secret FROM account WHERE id = :id")
    suspend fun secret(id: Long): ByteArray?

    @Query("UPDATE account SET secret = :secret WHERE id = :id")
    suspend fun setSecret(id: Long, secret: ByteArray)

    /** -1 when the address is already here. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(account: AccountEntity): Long

    @Update(entity = AccountEntity::class)
    suspend fun update(account: AccountUpdate)

    @Query("DELETE FROM account WHERE id = :id")
    suspend fun delete(id: Long)

    /** Leaves the text of a message that is already here. */
    @Upsert(entity = MessageEntity::class)
    suspend fun put(messages: List<MessageHead>)

    @Query("UPDATE message SET text = :text WHERE accountId = :id AND uid = :uid")
    suspend fun setText(id: Long, uid: Long, text: String)

    @Query("DELETE FROM message WHERE accountId = :id AND uid NOT IN (:uids)")
    suspend fun keepOnly(id: Long, uids: List<Long>)

    @Query("DELETE FROM pending_op WHERE accountId = :id")
    suspend fun clearQueue(id: Long)

    @Insert
    suspend fun queue(changes: List<OpEntity>)
}

@Database(entities = [AccountEntity::class, MessageEntity::class, OpEntity::class], version = 3, exportSchema = false)
@TypeConverters(Times::class)
abstract class MailDatabase : RoomDatabase() {
    internal abstract fun mail(): MailDao

    companion object {
        /** Every version there has been. Without its step here, a phone with an older one could not open its mail. */
        val STEPS: Array<Migration> = arrayOf(
            Migration(1, 2) { it.execSQL("ALTER TABLE message ADD COLUMN reader INTEGER NOT NULL DEFAULT 0") },
            Migration(2, 3) { it.execSQL("ALTER TABLE message ADD COLUMN files TEXT NOT NULL DEFAULT ''") },
        )
    }
}
