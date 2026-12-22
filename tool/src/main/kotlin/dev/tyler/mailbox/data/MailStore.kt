package dev.tyler.mailbox.data

import kotlinx.coroutines.flow.Flow

/** What is kept on the phone. Every write is one transaction: after a crash it is there whole or not at all. */
interface MailStore {
    /** In the order the accounts were added. */
    val mailboxes: Flow<List<Mailbox>>

    suspend fun readAll(): List<Mailbox>
    suspend fun read(id: Long): Mailbox?

    /** Null when the message, or its text, is not here. */
    suspend fun text(id: Long, uid: Long): String?

    /** As sealed by [SecretStore]. */
    suspend fun secret(id: Long): ByteArray?

    /**
     * Replaces the mailbox by what [change] makes of it, and with it the password if [secret] is a new one. Null, and
     * nothing done, when the account is gone.
     */
    suspend fun update(id: Long, secret: ByteArray? = null, change: (Mailbox) -> Write): Mailbox?

    /** Null when the account is already here. An id is never used again. */
    suspend fun add(account: Account, secret: ByteArray): Long?
    suspend fun remove(id: Long)
}
