package dev.tyler.mailbox.data

import androidx.room.withTransaction
import dev.tyler.mailbox.engine.sync.PendingOp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class RoomStore(private val database: MailDatabase) : MailStore {
    private val mail = database.mail()

    override val mailboxes: Flow<List<Mailbox>> = mail.watch().map { all -> all.map(::mailbox) }

    override suspend fun readAll(): List<Mailbox> = mail.readAll().map(::mailbox)
    override suspend fun read(id: Long): Mailbox? = mail.read(id)?.let(::mailbox)
    override suspend fun text(id: Long, uid: Long): String? = mail.text(id, uid)
    override suspend fun secret(id: Long): ByteArray? = mail.secret(id)

    override suspend fun update(id: Long, secret: ByteArray?, change: (Mailbox) -> Write): Mailbox? = database.withTransaction {
        val before = read(id) ?: return@withTransaction null
        val write = change(before)
        val after = write.mailbox
        if (secret != null) mail.setSecret(id, secret)
        if (after.account != before.account) mail.update(AccountUpdate(id, after.account.head()))
        if (after.messages != before.messages) {
            mail.keepOnly(id, after.messages.map { it.uid })
            mail.put(after.messages.map { it.head(id) })
        }
        write.texts.forEach { (uid, text) -> mail.setText(id, uid, text) }
        if (after.queue != before.queue) {
            mail.clearQueue(id)
            mail.queue(after.queue.map { OpEntity(0, id, it.uid, it.uidValidity, it.change, it.createdAt, it.dueAt) })
        }
        after
    }

    override suspend fun add(account: Account, secret: ByteArray): Long? = mail.insert(AccountEntity(account.head(), secret)).takeIf { it > 0 }
    override suspend fun remove(id: Long) = mail.delete(id)

    private fun mailbox(rows: MailboxRows): Mailbox = Mailbox(
        rows.account.head.run {
            Account(rows.account.id, provider, address, loginName, archive, trash, canArchive, canTrash, uidValidity, depth, isEnd, lastCheckedAt, problem, words, changeRefused)
        },
        rows.messages.sortedByDescending { it.uid }.map { it.run { Message(uid, sender, address, subject, receivedAt, seen, flagged, readable, body, cut, attachments, reader, storedFiles(files)) } },
        rows.queue.sortedBy { it.id }.map { PendingOp(it.uid, it.uidValidity, it.change, it.createdAt, it.dueAt) },
    )

    private fun Account.head() = AccountHead(provider, address, loginName, archive, trash, canArchive, canTrash, uidValidity, depth, isEnd, lastCheckedAt, problem, words, changeRefused)

    private fun Message.head(accountId: Long) = MessageHead(accountId, uid, sender, address, subject, receivedAt, seen, flagged, readable, body, cut, attachments, reader, files.stored())
}
