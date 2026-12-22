package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.account.isPresent
import dev.tyler.mailbox.engine.imap.Credentials
import dev.tyler.mailbox.engine.imap.Targets
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.net.Connection
import dev.tyler.mailbox.engine.net.Deadline
import dev.tyler.mailbox.engine.sync.AccountState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.Fetched
import dev.tyler.mailbox.engine.sync.MailSync
import dev.tyler.mailbox.engine.sync.Outcome
import dev.tyler.mailbox.engine.sync.PendingOp
import dev.tyler.mailbox.engine.sync.SignedIn
import dev.tyler.mailbox.engine.sync.Trouble
import dev.tyler.mailbox.engine.sync.dueOps
import java.io.IOException
import java.time.Clock
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The account being checked, and those still to come. */
data class Checking(val current: Long, val next: List<Long>)

/** Load 25 more: running while [problem] is null, or how it failed. */
data class Loading(val problem: Problem?, val words: String?)

sealed interface AddResult {
    class Added(val id: Long) : AddResult
    data object AlreadyHere : AddResult

    /** The phone would not encrypt or store the password. */
    data object NotStored : AddResult
    class Failed(val problem: Problem, val words: String?) : AddResult
}

/**
 * The only caller of the engine, and the only writer of the store. It connects for five things: a check, loading
 * older mail, sending changes, trying a sign-in, and fetching a file, each because of a press. One connection is open at a time.
 *
 * [scope] outlives the screens, so that leaving one does not end what it began.
 */
class MailRepository(
    private val store: MailStore,
    private val secrets: SecretStore,
    dial: (Provider, Deadline) -> Connection,
    private val shelf: Shelf,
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
    private val sendingFor = MutableStateFlow<Long?>(null)

    /** Whoever is waiting for a file. */
    @Volatile
    private var fetching: Job? = null

    /** The account whose session is running, whatever for. Its waiting changes are on their way. */
    val connectedTo: StateFlow<Long?> = sendingFor

    /** What the last session of each account could not send. It takes something newer to try again. Guarded by [desk]. */
    private val unsent = HashMap<Long, Set<PendingOp>>()

    val mailboxes: Flow<List<Mailbox>> = store.mailboxes

    private val checkingNow = MutableStateFlow<Checking?>(null)
    val checking: StateFlow<Checking?> = checkingNow

    private val loadingNow = MutableStateFlow<Map<Long, Loading>>(emptyMap())

    /** By account. */
    val loading: StateFlow<Map<Long, Loading>> = loadingNow

    /**
     * Runs [action] to its end, even if the screen that asked for it closes. Screens use this for everything but a
     * sign-in, which ends with its screen.
     */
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
                store.update(id, secret) { Write(it.copy(account = it.account.copy(loginName = now.loginName, problem = null, words = null))) }
                unsent.remove(id)
            }
            loadingNow.update { if (it.isRunning(id)) it else it - id }
            // Changes that waited for it go at once. CHECK may still be minutes away.
            scope.launch { flush(id) }
            AddResult.Added(id)
        }
    }

    private suspend fun signedIn(provider: Provider, address: String, password: String, keep: suspend (SignedIn, ByteArray) -> AddResult): AddResult {
        // The line is held until the password is stored, so that a check that is waiting for it does not try the old one.
        return line.withLock {
            when (val outcome = connected { sync.checkSignIn(provider, Credentials(address, password), it) }) {
                is Outcome.Done -> {
                    val secret = try {
                        withContext(io) { secrets.seal(password) }
                    } catch (e: SecretStore.Unavailable) {
                        return AddResult.NotStored
                    }
                    try {
                        keep(outcome.value, secret)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The database would not take it: a full disk, say.
                        AddResult.NotStored
                    }
                }
                is Outcome.Failed -> problem(outcome.trouble).let { (problem, words) -> AddResult.Failed(problem, words) }
                Outcome.NothingToDo -> AddResult.NotStored
            }
        }
    }

    suspend fun remove(id: Long) = desk.withLock { store.remove(id) }

    // Mail

    /** Checks each account that is due, one after the other. */
    suspend fun check() {
        val due = store.readAll().dueNow(clock.instant()).map { it.account.id }
        if (due.isEmpty() || !checkingNow.compareAndSet(null, Checking(due.first(), due.drop(1)))) return
        loadingNow.update { all -> all.filterKeys { it !in due || all.isRunning(it) } }
        try {
            due.forEachIndexed { i, id ->
                checkingNow.value = Checking(id, due.drop(i + 1))
                session(id, wasCheck = true, sync::check, isWorthIt = { box, _ -> !box.isRefused }) { box, result -> box.afterCheck(result, clock.instant()) }
            }
        } finally {
            checkingNow.value = null
        }
    }

    /** Adds the 25 messages below the last one listed. */
    suspend fun loadMore(id: Long) {
        if (store.read(id)?.canLoadMore != true) return
        val before = loadingNow.getAndUpdate { if (it.isRunning(id)) it else it + (id to Loading(null, null)) }
        if (before.isRunning(id)) return
        var failure: Loading? = null
        try {
            failure = session(id, wasCheck = false, sync::loadMore, isWorthIt = { box, _ -> box.canLoadMore }) { b, result -> b.afterLoad(result) }?.let { (problem, words) -> Loading(problem, words) }
        } finally {
            loadingNow.update { if (failure == null) it - id else it + (id to failure) }
        }
    }

    /**
     * Changes the row, and sends the change: at once, or for a move when its eight seconds are over. [uidValidity] is
     * the one of the list on screen.
     */
    suspend fun tap(id: Long, uidValidity: Long, uid: Long, change: Change) {
        var made: PendingOp? = null
        desk.withLock {
            store.update(id) { box -> Write(box.afterTap(uidValidity, uid, change, clock.instant()).also { made = if (it === box) null else it.queue.last() }) }
        }
        val op = made ?: return
        scope.launch {
            if (change.isMove) {
                wait(Limits.HOLD_MS)
                // The clock may have been corrected in the meantime. What counts is that the wait is over.
                if (!release(id) { listOf(op) }) return@launch
            }
            flush(id)
        }
    }

    suspend fun undo(id: Long, uid: Long) {
        desk.withLock { store.update(id) { it.afterUndo(uid, sending(id), clock.instant()).let(::Write) } }
    }

    /** Ends the offer to undo, as opening a message or leaving the list does. With nothing held, no connection is made. */
    suspend fun release(id: Long) {
        if (release(id) { box -> box.queue.filter { it.change.isMove } }) scope.launch { flush(id) }
    }

    /**
     * Fetches one file, for as long as the caller waits for it: a screen that closes ends it. [uidValidity] is the one
     * of the list on screen. Waiting changes are left alone, and so is what is known about them. [onBytes] is told how
     * many bytes of the file are here.
     */
    suspend fun fetch(id: Long, uidValidity: Long, uid: Long, wanted: Attached, onBytes: (Long) -> Unit): Fetching {
        val mine = currentCoroutineContext().job
        fetching = mine
        return try {
            line.withLock { fetchOnLine(id, uidValidity, uid, wanted, onBytes) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The database would not answer: a full disk, say.
            Fetching.NotStored
        } finally {
            if (fetching === mine) fetching = null
        }
    }

    /** For when the tool's first screen opens: the system can close its window without telling the screens that were on it. */
    fun dropFiles() {
        fetching?.cancel()
        shelf.clear()
    }

    private suspend fun fetchOnLine(id: Long, uidValidity: Long, uid: Long, wanted: Attached, onBytes: (Long) -> Unit): Fetching {
        val box = store.read(id)
        if (box == null || box.account.uidValidity != uidValidity) return Fetching.Gone
        if (box.isRefused) return Fetching.Failed(Problem.PASSWORD_REFUSED, null)
        val password = store.secret(id)?.let { withContext(io) { secrets.open(it) } } ?: return Fetching.Failed(Problem.PASSWORD_LOST, null)
        val file = shelf.next()
        var isStored = true
        var isWhole = false
        var refusal: Trouble? = null
        try {
            val outcome = connected(Limits.FILE_SESSION_MS) { deadline ->
                try {
                    file.outputStream().use { out ->
                        var bytes = 0L
                        sync.fetch(box.state(password, emptyList()), uid, wanted, deadline) { piece ->
                            out.write(piece)
                            bytes += piece.size
                            onBytes(bytes)
                        }
                    }.also { refusal = (it as? Outcome.Failed)?.trouble as? Trouble.PasswordRefused }
                } catch (e: IOException) {
                    // What goes wrong with the server is an outcome. This is the phone, which is full.
                    isStored = false
                    Outcome.NothingToDo
                }
            }
            return when {
                !isStored -> Fetching.NotStored
                outcome is Outcome.Done -> when (outcome.value) {
                    Fetched.WHOLE -> Fetching.Here(file).also { isWhole = true }
                    Fetched.GONE -> Fetching.Gone
                    Fetched.TOO_LARGE -> Fetching.TooLarge
                }
                else -> {
                    val (problem, words) = if (outcome is Outcome.Failed) problem(outcome.trouble) else Problem.UNREADABLE to null
                    Fetching.Failed(problem, words)
                }
            }
        } finally {
            if (!isWhole) file.delete()
            refusal?.let { keepRefusal(id, it) }
        }
    }

    /** Nothing else may try that password either, so this is written down even if whoever asked has gone. */
    private suspend fun keepRefusal(id: Long, refusal: Trouble) = withContext(NonCancellable) {
        try {
            val (problem, words) = problem(refusal)
            desk.withLock { store.update(id) { Write(it.afterFailure(problem, words, emptyList(), wasCheck = false)) } }
        } catch (e: Exception) {
            // Then the next check finds out for itself.
        }
    }

    /** Whether there was a move to release. One that is being sent is left as it is, so that its answer still finds it. */
    private suspend fun release(id: Long, which: (Mailbox) -> List<PendingOp>): Boolean = desk.withLock {
        var any = false
        store.update(id) { box ->
            val held = which(box).filter { it in box.queue && it !in sending(id) }
            any = held.isNotEmpty()
            Write(box.afterHold(held, clock.instant()))
        }
        any
    }

    private fun sending(id: Long): Set<PendingOp> = if (sendingFor.value == id) sending else emptySet()

    /** Of several taps that wait for the line, the first sends them all. If it could not, the others do not try again. */
    private suspend fun flush(id: Long) {
        session(
            id, wasCheck = false, sync::flush,
            isWorthIt = { box, due -> !unsent[id].orEmpty().containsAll(due) && box.account.problem?.isAboutPassword != true },
        ) { box, result -> Write(box.afterFlush(result)) }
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
            unsent.remove(id)
            sending = due.toSet()
            sendingFor.value = id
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
                if (failed != null) unsent[id] = sending
                sending = emptySet()
                failed
            }
        } finally {
            sending = emptySet()
            sendingFor.value = null
        }
    }

    /** A fault in the engine must not take the tool down with every check: it counts as a reply that could not be read. */
    private suspend fun <T> connected(millis: Long = Limits.SESSION_MS, run: (Deadline) -> Outcome<T>): Outcome<T> = withContext(io) {
        Deadline(millis).use { deadline ->
            // A blocked read does not notice a cancel. Closing the socket under it does the work.
            val watch = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { deadline.cancel() } }
            try {
                run(deadline).also { deadline.close() }
            } catch (e: RuntimeException) {
                Outcome.Failed(Trouble.Unreadable, emptyList())
            } finally {
                watch.cancel()
            }
        }
    }

    private fun Map<Long, Loading>.isRunning(id: Long): Boolean = get(id)?.let { it.problem == null } == true

    private fun Mailbox.state(password: String, due: List<PendingOp>) = AccountState(
        account.provider, Credentials(account.address, password, account.loginName), Targets(account.archive, account.trash), account.uidValidity,
        listed = messages.map { it.uid },
        haveText = haveText,
        queue = due,
    )
}
