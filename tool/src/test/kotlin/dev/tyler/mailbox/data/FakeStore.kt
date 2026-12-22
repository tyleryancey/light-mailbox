package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.sync.BodyState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/** What the database does, in memory. MailRepositoryTest is run against the real one on the phone. */
class FakeStore : MailStore {
    private val all = MutableStateFlow<List<Mailbox>>(emptyList())
    private val secrets = HashMap<Long, ByteArray>()
    private val texts = HashMap<Pair<Long, Long>, String>()
    private var lastId = 0L

    override val mailboxes: Flow<List<Mailbox>> = all

    override suspend fun readAll(): List<Mailbox> = all.value
    override suspend fun read(id: Long): Mailbox? = all.value.find { it.account.id == id }
    override suspend fun text(id: Long, uid: Long): String? = texts[id to uid].takeIf { read(id)?.messages?.any { it.uid == uid && it.body == BodyState.READY } == true }
    override suspend fun secret(id: Long): ByteArray? = secrets[id]

    override suspend fun update(id: Long, change: (Mailbox) -> Write): Mailbox? {
        val write = change(read(id) ?: return null)
        val after = write.mailbox
        all.value = all.value.map { if (it.account.id == id) after else it }
        val kept = after.messages.map { id to it.uid }.toSet()
        texts.keys.removeAll { it.first == id && it !in kept }
        write.texts.forEach { (uid, text) -> if (id to uid in kept) texts[id to uid] = text }
        return after
    }

    override suspend fun add(account: Account, secret: ByteArray): Long? {
        if (all.value.any { it.account.provider == account.provider && it.account.address.equals(account.address, ignoreCase = true) }) return null
        lastId += 1
        secrets[lastId] = secret
        all.value += Mailbox(account.copy(id = lastId), emptyList(), emptyList())
        return lastId
    }

    override suspend fun setSecret(id: Long, secret: ByteArray) { secrets[id] = secret }

    override suspend fun remove(id: Long) {
        all.value = all.value.filterNot { it.account.id == id }
        secrets.remove(id)
        texts.keys.removeAll { it.first == id }
    }
}
