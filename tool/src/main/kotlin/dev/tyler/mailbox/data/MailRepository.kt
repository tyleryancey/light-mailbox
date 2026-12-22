package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.account.isPresent
import dev.tyler.mailbox.engine.imap.Credentials
import dev.tyler.mailbox.engine.imap.Targets
import dev.tyler.mailbox.engine.net.Connection
import dev.tyler.mailbox.engine.net.Deadline
import dev.tyler.mailbox.engine.sync.AccountState
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.MailSync
import dev.tyler.mailbox.engine.sync.Outcome
import dev.tyler.mailbox.engine.sync.PendingOp
import dev.tyler.mailbox.engine.sync.SignedIn
import dev.tyler.mailbox.engine.sync.Trouble
import dev.tyler.mailbox.engine.sync.canLoadMore
import dev.tyler.mailbox.engine.sync.dueAccounts
import dev.tyler.mailbox.engine.sync.dueOps
import dev.tyler.mailbox.engine.sync.releaseHeld
import java.time.Clock
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The account being checked, and those still to come. */
data class Checking(val current: Long, val next: List<Long>)

/** Load 25 more, running for [id] while [problem] is null, or how it failed. */
data class Loading(val id: Long, val problem: Problem?, val words: String?)

sealed interface AddResult {
    class Added(val id: Long) : AddResult
    data object AlreadyHere : AddResult

    /** The phone would not encrypt the password, so nothing was stored. */
    data object NotStored : AddResult
    class Failed(val problem: Problem, val words: String?) : AddResult
}

/**
 * The only caller of the engine, and the only writer of the store. It connects for four things: a check, loading
 * older mail, sending changes, and trying a sign-in, each because of a press. One connection is open at a time.
 *
 * [scope] outlives the screens, so that leaving one does not end what it began.
 */
class MailRepository(
    private val store: MailStore,
    private val secrets: SecretStore,
    dial: (Provider, Deadline) -> Connection,
    private val clock: Clock,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val wait: suspend (Long) -> Unit = ::delay,
) {
    private val sync = MailSync(dial, clock)

    /** Held for as long as a session lasts. */
    private val line = Mutex()

    /** Held only while the store is read and written, never while connected, so that a tap does not wait for a server. */
    private val desk = Mutex()

    /** What the running session has picked up. Guarded by [desk]. */
    private var sending: Set<PendingOp> = emptySet()
    private var sendingFor: Long? = null

    val mailboxes: Flow<List<Mailbox>> = store.mailboxes

    private val checkingNow = MutableStateFlow<Checking?>(null)
    val checking: StateFlow<Checking?> = checkingNow

    private val loadingNow = MutableStateFlow<Loading?>(null)
    val loading: StateFlow<Loading?> = loadingNow

    /** Runs [action] to its end, even if the screen that asked for it closes. */
    fun act(action: suspend MailRepository.() -> Unit) {
        scope.launch { action() }
    }

    suspend fun text(id: Long, uid: Long): String? = store.text(id, uid)

    // Accounts

    /** Kept only if the server lets it in. [address] and [password] are cleaned already. */
    suspend fun add(provider: Provider, address: String, password: String): AddResult {
        if (isPresent(store.readAll().map { it.account.provider to it.account.address }, provider, address)) return AddResult.AlreadyHere
        return signedIn(provider, address, password) { now, secret ->
            val account = Account(
                provider = provider, address = address, loginName = now.loginName,
                archive = now.targets.archive, trash = now.targets.trash, canArchive = now.canArchive, canTrash = now.canTrash,
            )
            store.add(account, secret)?.let(AddResult::Added) ?: AddResult.AlreadyHere
        }
    }

    /** For an account whose password was refused or lost. Its mail stays. */
    suspend fun changePassword(id: Long, password: String): AddResult {
        val account = store.read(id)?.account ?: return AddResult.NotStored
        return signedIn(account.provider, account.address, password) { now, secret ->
            desk.withLock {
                store.setSecret(id, secret)
                store.update(id) { Write(it.copy(account = it.account.copy(loginName = now.loginName, problem = null, words = null))) }
            }
            AddResult.Added(id)
        }
    }

    private suspend fun signedIn(provider: Provider, address: String, password: String, keep: suspend (SignedIn, ByteArray) -> AddResult): AddResult {
        val outcome = line.withLock { connected { sync.checkSignIn(provider, Credentials(address, password), it) } }
        return when (outcome) {
            is Outcome.Done -> {
                val secret = try {
                    withContext(io) { secrets.seal(password) }
                } catch (e: SecretStore.Unavailable) {
                    return AddResult.NotStored
                }
                keep(outcome.value, secret)
            }
            is Outcome.Failed -> problem(outcome.trouble).let { (problem, words) -> AddResult.Failed(problem, words) }
            Outcome.NothingToDo -> AddResult.NotStored
        }
    }

    suspend fun remove(id: Long) = desk.withLock { store.remove(id) }

    // Mail

    /** Checks each account that is due, one after the other. */
    suspend fun check() {
        val boxes = store.readAll()
        // A check that failed starts no wait.
        val due = dueAccounts(boxes.map { if (it.account.problem == null) it.account.lastCheckedAt else null }, clock.instant()).map { boxes[it].account.id }
        if (due.isEmpty() || !checkingNow.compareAndSet(null, Checking(due.first(), due.drop(1)))) return
        try {
            due.forEachIndexed { i, id ->
                checkingNow.value = Checking(id, due.drop(i + 1))
                session(id, wasCheck = true, sync::check) { box, result -> box.afterCheck(result, clock.instant()) }
            }
        } finally {
            checkingNow.value = null
        }
    }

    /** Adds the 25 messages below the last one listed. */
    suspend fun loadMore(id: Long) {
        val box = store.read(id) ?: return
        if (box.messages.isEmpty() || !canLoadMore(box.account.depth, box.account.isEnd) || loadingNow.value?.problem == null && loadingNow.value != null) return
        loadingNow.value = Loading(id, null, null)
        var failure: Loading? = null
        try {
            failure = session(id, wasCheck = false, sync::loadMore) { b, result -> b.afterLoad(result) }?.let { (problem, words) -> Loading(id, problem, words) }
        } finally {
            loadingNow.value = failure
        }
    }

    /** Changes the row, and sends the change: at once, or for a move when its eight seconds are over. */
    suspend fun tap(id: Long, uid: Long, change: Change) {
        desk.withLock { store.update(id) { Write(it.afterTap(uid, change, clock.instant())) } }
        scope.launch {
            if (change.isMove) wait(Limits.HOLD_MS + HOLD_MARGIN_MS)
            flush(id)
        }
    }

    suspend fun undo(id: Long, uid: Long) {
        desk.withLock { store.update(id) { Write(it.afterUndo(uid, if (sendingFor == id) sending else emptySet(), clock.instant())) } }
    }

    /** Ends the offer to undo, as opening a message or leaving the list does. */
    suspend fun release(id: Long) {
        desk.withLock { store.update(id) { Write(it.copy(queue = releaseHeld(it.queue, clock.instant()))) } }
        scope.launch { flush(id) }
    }

    private suspend fun flush(id: Long) {
        session(id, wasCheck = false, sync::flush, isWorthIt = { box, due -> due.isNotEmpty() && box.account.problem?.isAboutPassword != true }) { box, result -> Write(box.afterFlush(result)) }
    }

    /**
     * One session for one account: reads what the engine needs, connects, and stores the result. The store is free in
     * between. Gives what went wrong, or null.
     */
    private suspend fun <T> session(
        id: Long, wasCheck: Boolean, run: (AccountState, Deadline) -> Outcome<T>,
        isWorthIt: (Mailbox, List<PendingOp>) -> Boolean = { _, _ -> true }, store: (Mailbox, T) -> Write,
    ): Pair<Problem, String?>? = line.withLock {
        val mail = this.store
        val (box, due) = desk.withLock {
            val box = mail.read(id) ?: return null
            val due = dueOps(box.queue, clock.instant())
            if (!isWorthIt(box, due)) return null
            sending = due.toSet()
            sendingFor = id
            box to due
        }
        try {
            val password = mail.secret(id)?.let { withContext(io) { secrets.open(it) } }
            val outcome = if (password == null) null else connected { run(box.state(password, due), it) }
            desk.withLock {
                val failed = when (outcome) {
                    null -> Problem.PASSWORD_LOST to null
                    is Outcome.Failed -> problem(outcome.trouble)
                    else -> null
                }
                if (failed != null) {
                    val settled = (outcome as? Outcome.Failed)?.settled.orEmpty()
                    mail.update(id) { Write(it.afterFailure(failed.first, failed.second, settled, wasCheck)) }
                } else if (outcome is Outcome.Done) {
                    mail.update(id) { store(it, outcome.value) }
                }
                sending = emptySet()
                failed
            }
        } finally {
            sending = emptySet()
        }
    }

    /** A fault in the engine must not take the tool down with every check: it counts as a reply that could not be read. */
    private suspend fun <T> connected(run: (Deadline) -> Outcome<T>): Outcome<T> = withContext(io) {
        Deadline(Limits.SESSION_MS).use {
            try {
                run(it)
            } catch (e: RuntimeException) {
                Outcome.Failed(Trouble.Unreadable, emptyList())
            }
        }
    }

    private fun Mailbox.state(password: String, due: List<PendingOp>) = AccountState(
        account.provider, Credentials(account.address, password, account.loginName), Targets(account.archive, account.trash), account.uidValidity,
        listed = messages.map { it.uid },
        // One that did not come, or could not be read, is asked for again.
        haveText = messages.filter { it.body != BodyState.UNREADABLE }.map { it.uid }.toSet(),
        queue = due,
    )

    private companion object {
        /** So that the clock has certainly passed the time when the wait is over. */
        const val HOLD_MARGIN_MS = 50L
    }
}
