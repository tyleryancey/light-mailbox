package dev.tyler.mailbox.ui

import dev.tyler.mailbox.data.AddResult
import dev.tyler.mailbox.data.Checking
import dev.tyler.mailbox.data.Fetching
import dev.tyler.mailbox.data.Loading
import dev.tyler.mailbox.data.Mailbox
import dev.tyler.mailbox.data.Problem
import dev.tyler.mailbox.data.canLoadMore
import dev.tyler.mailbox.data.isAboutPassword
import dev.tyler.mailbox.data.isRefused
import dev.tyler.mailbox.data.nextCheckAt
import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.Provider
import dev.tyler.mailbox.engine.mime.Attached
import dev.tyler.mailbox.engine.mime.FileKind
import dev.tyler.mailbox.engine.mime.shownTime
import dev.tyler.mailbox.engine.sync.BodyState
import dev.tyler.mailbox.engine.sync.Change
import dev.tyler.mailbox.engine.sync.dueOps
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/*
 * What each screen says, worked out here so that it can be tested. The screens only draw it.
 */

// Home

/** A row that is not [bright] has nothing new, and is drawn in the secondary grey. */
data class HomeRow(val id: Long, val address: String, val time: String?, val dot: Boolean, val line: String, val note: String?, val bright: Boolean)
data class HomeButton(val label: String, val enabled: Boolean)

/** [button] is null during a check. At [changesAt] the same mailboxes read differently. */
data class HomeState(val rows: List<HomeRow>, val button: HomeButton?, val changesAt: Instant?)

fun homeState(boxes: List<Mailbox>, checking: Checking?, sending: Long?, now: Instant, zone: ZoneId): HomeState {
    val next = boxes.nextCheckAt(now)
    return HomeState(
        rows = boxes.map { box ->
            val account = box.account
            val problem = account.problem
            val isHeld = checking?.current == account.id || checking?.next?.contains(account.id) == true
            val waiting = dueOps(box.queue, now).size
            HomeRow(
                account.id, account.address,
                time = account.lastCheckedAt?.let { shownTime(it, now, zone) },
                dot = problem == null && box.unread > 0,
                line = when {
                    checking?.current == account.id -> CHECKING
                    isHeld -> "Next"
                    problem != null -> sentence(problem, account.words)
                    account.lastCheckedAt == null -> NOT_CHECKED
                    box.unread == 0 -> "Nothing unread"
                    else -> "${box.unread} unread"
                },
                note = when {
                    isHeld -> null
                    problem == Problem.PASSWORD_REFUSED && waiting > 0 -> remedy(problem) + if (waiting == 1) " 1 change is waiting for it." else " $waiting changes are waiting for it."
                    problem != null -> remedy(problem)
                    account.changeRefused -> "The server refused that change. The message is as it was."
                    waiting > 0 && sending != account.id -> if (waiting == 1) "1 change is waiting for a connection." else "$waiting changes are waiting for a connection."
                    else -> account.words
                },
                bright = checking?.current == account.id || !isHeld && (problem != null || box.unread > 0),
            )
        },
        button = when {
            checking != null || boxes.all { it.isRefused } -> null
            next == null -> HomeButton("CHECK", true)
            else -> HomeButton("CHECK AT ${next.format("h:mm", zone)}", false)
        },
        changesAt = next,
    )
}

/** What went wrong. With SAID, that is for the server to say. */
fun sentence(problem: Problem, words: String?): String = when (problem) {
    Problem.NO_CONNECTION -> "No connection."
    Problem.NOT_SECURE -> "Couldn’t make a secure connection."
    Problem.PASSWORD_REFUSED -> "The app password was refused."
    Problem.PASSWORD_LOST -> "The app password is needed again."
    Problem.NO_ANSWER -> "The server didn’t answer."
    Problem.UNREADABLE -> "The server sent something this tool couldn’t read."
    Problem.SAID -> words.orEmpty().ifEmpty { "The server refused, and didn’t say why." }
}

private fun remedy(problem: Problem): String? = when (problem) {
    Problem.NO_CONNECTION -> "Nothing was checked."
    Problem.NOT_SECURE -> "Nothing was sent."
    Problem.PASSWORD_REFUSED -> "Enter a new one in Accounts."
    Problem.PASSWORD_LOST -> "Enter it in Accounts."
    Problem.NO_ANSWER -> "Try again later."
    Problem.UNREADABLE -> "Nothing was changed."
    Problem.SAID -> null
}

// Inbox

data class InboxRow(val uid: Long, val sender: String, val subject: String, val time: String, val unread: Boolean, val flagged: Boolean)
data class Undo(val uid: Long, val label: String)
enum class LoadMore { OFFERED, RUNNING }

/** [end] closes the list, and [more] is what follows it. At [changesAt] the offer to undo is over. */
data class InboxState(
    /** The mailbox that the rows' numbers belong to. */
    val uidValidity: Long?,
    val title: String,
    val detail: String,
    val rows: List<InboxRow>,
    val end: String,
    val more: LoadMore?,
    val undo: Undo?,
    val changesAt: Instant?,
)

fun inboxState(box: Mailbox, loading: Loading?, checking: Checking?, now: Instant, zone: ZoneId): InboxState {
    val account = box.account
    val rows = box.visible
    val held = box.undoable(now)
    val more = when {
        rows.isEmpty() || !box.canLoadMore -> null
        loading != null && loading.problem == null -> LoadMore.RUNNING
        else -> LoadMore.OFFERED
    }
    return InboxState(
        account.uidValidity,
        title = account.address,
        detail = when {
            checking?.current == account.id -> CHECKING
            account.lastCheckedAt == null -> NOT_CHECKED
            else -> "Checked " + (if (daysAgo(account.lastCheckedAt, now, zone) == 0L) "" else shownTime(account.lastCheckedAt, now, zone) + " ") + account.lastCheckedAt.format("h:mm a", zone)
        },
        rows = rows.map {
            InboxRow(
                it.uid,
                sender = if (it.readable) it.sender.ifEmpty { NO_SENDER } else UNREADABLE_ROW,
                subject = if (it.readable) it.subject.ifEmpty { NO_SUBJECT } else "",
                time = it.receivedAt?.let { at -> shownTime(at, now, zone) }.orEmpty(),
                unread = !it.seen, flagged = it.flagged,
            )
        },
        end = when {
            more == LoadMore.OFFERED && loading?.problem != null -> sentence(loading.problem, loading.words) + " Nothing was loaded."
            more != null -> "That’s the newest ${rows.size}."
            rows.isNotEmpty() && account.isEnd -> "That’s everything in the inbox."
            rows.isNotEmpty() -> "That’s the newest ${rows.size}." + if (box.isRefused) "" else " Older mail is on a computer."
            account.lastCheckedAt == null -> ""
            account.isEnd -> "Nothing in the inbox."
            else -> "Nothing left here." + if (box.isRefused) "" else " Older mail comes with the next check."
        }.let { end -> if (box.isRefused) "$end ${sentence(Problem.PASSWORD_REFUSED, null)}".trim() else end },
        more = more,
        undo = held?.let { Undo(it.uid, if (it.change == Change.ARCHIVE) "UNDO ARCHIVE" else "UNDO TRASH") },
        changesAt = held?.dueAt,
    )
}

// Message

data class MessageState(
    val uid: Long,
    val sender: String,
    val subject: String,
    val address: String,
    val time: String,
    val seen: Boolean,
    val flagged: Boolean,
    val canArchive: Boolean,
    val canTrash: Boolean,
    val hasText: Boolean,
    val notes: List<String>,
    val files: List<FileRow>,
    /** The next older message in the list. */
    val next: Long?,
)

/** Null when the message is no longer in the list. */
fun messageState(box: Mailbox, uid: Long, zone: ZoneId, now: Instant): MessageState? {
    val rows = box.visible
    val at = rows.indexOfFirst { it.uid == uid }
    val message = rows.getOrNull(at) ?: return null
    return MessageState(
        uid,
        sender = if (message.readable) message.sender.ifEmpty { NO_SENDER } else "",
        subject = if (message.readable) message.subject.ifEmpty { NO_SUBJECT } else UNREADABLE_ROW,
        address = message.address,
        time = message.receivedAt?.let {
            when {
                daysAgo(it, now, zone) in 0L..6L -> it.format("EEEE h:mm a", zone)
                it.atZone(zone).year == now.atZone(zone).year -> it.format("MMMM d, h:mm a", zone)
                else -> it.format("MMMM d, yyyy, h:mm a", zone)
            }
        }.orEmpty(),
        seen = message.seen, flagged = message.flagged,
        canArchive = box.account.canArchive, canTrash = box.account.canTrash,
        hasText = message.body == BodyState.READY,
        notes = listOfNotNull(
            if (message.body != BodyState.READY) "This message can’t be shown as text." else if (message.cut) "This message continues on a computer." else null,
            when (if (message.files.isEmpty()) message.attachments else 0) {
                0 -> null
                1 -> "1 attachment, not shown here."
                else -> "${message.attachments} attachments, not shown here."
            },
        ),
        files = message.files.map(::fileRow),
        next = rows.getOrNull(at + 1)?.uid,
    )
}

// Files

/** [canOpen]: a tap fetches it. */
data class FileRow(val file: Attached, val name: String, val detail: String, val canOpen: Boolean)

fun fileRow(file: Attached): FileRow {
    val kind = when (file.kind) {
        FileKind.PICTURE -> "Picture"
        FileKind.SOUND -> "Sound"
        FileKind.TEXT -> "Text"
        FileKind.PDF -> "PDF"
        FileKind.VIDEO -> "Video"
        FileKind.OTHER -> if (file.type.startsWith("message/")) "Message" else "File"
    }
    val canOpen = file.opens && file.bytes <= Limits.FILE_BYTES
    val about = listOfNotNull(kind.takeIf { file.name.isNotEmpty() }, shownSize(file.bytes)).joinToString(", ")
    return FileRow(file, file.name.ifEmpty { kind }, listOf(about, if (canOpen) "" else AT_A_COMPUTER).filter { it.isNotEmpty() }.joinToString(". "), canOpen)
}

/** Null when nobody said. Rounded, since it is worked out from another number. */
fun shownSize(bytes: Long): String? = when {
    bytes <= 0 -> null
    bytes < 999_500 -> "${maxOf(1, (bytes + 500) / 1_000)} KB"
    bytes < 9_950_000 -> "${(bytes + 50_000) / 1_000_000}.${(bytes + 50_000) / 100_000 % 10} MB".replace(".0 ", " ")
    else -> "${(bytes + 500_000) / 1_000_000} MB"
}

/** Null when it is here. */
fun sentence(result: Fetching): String? = when (result) {
    is Fetching.Here -> null
    Fetching.Gone -> "This message isn’t in the inbox any more."
    Fetching.TooLarge -> "This file is larger than 10 MB. $AT_A_COMPUTER"
    Fetching.NotStored -> "The phone couldn’t keep the file. It may be full."
    is Fetching.Failed -> sentence(result.problem, result.words)
}

fun canRepeat(result: Fetching): Boolean = result == Fetching.NotStored || (result is Fetching.Failed && !result.problem.isAboutPassword)

/** [size] was worked out, so it is not believed to the last byte. */
fun progress(bytes: Long, size: Long): String = "Getting the file\u2026" + if (bytes == 0L || size <= 0) "" else " ${minOf(99, bytes * 100 / size)}%"

fun clock(millis: Long): String {
    val seconds = millis / 1_000
    val minutes = if (seconds < 3_600) "${seconds / 60}" else "${seconds / 3_600}:" + "${seconds / 60 % 60}".padStart(2, '0')
    return "$minutes:" + "${seconds % 60}".padStart(2, '0')
}

fun soundPlace(at: Long, of: Long): String = clock(at) + if (of > 0) " of ${clock(of)}" else ""

/** It came, but it is not what it said, or in a form this phone does not know. */
fun cannotOpen(kind: FileKind): String = (if (kind == FileKind.SOUND) "This sound can\u2019t be played here. " else "This picture can\u2019t be shown here. ") + AT_A_COMPUTER

private const val AT_A_COMPUTER = "Open this at a computer."

// Adding an account

/** Null when it worked. */
fun sentence(result: AddResult): String? = when (result) {
    is AddResult.Added -> null
    AddResult.AlreadyHere -> "That account is already here."
    AddResult.NotStored -> "The phone couldn’t keep the password. Nothing was saved."
    is AddResult.Failed -> sentence(result.problem, result.words)
}

/**
 * Whether the same address and password may do better a second time. Repeating a refused password can lock an account.
 * A server that gives another reason, such as terms to accept on the web, may well take the same one afterwards.
 */
fun canRepeat(result: AddResult): Boolean = when (result) {
    is AddResult.Failed -> result.problem != Problem.PASSWORD_REFUSED
    AddResult.NotStored -> true
    AddResult.AlreadyHere, is AddResult.Added -> false
}

fun howTo(provider: Provider): List<String> = when (provider) {
    Provider.GMAIL -> listOf(
        "Gmail gives this phone a password of its own, separate from yours.",
        "On a computer, open your Google Account, then Security, then 2-Step Verification, then App passwords.",
        "It is 16 letters. Type it here once, or scan a code made on that computer.",
    )
    Provider.ICLOUD -> listOf(
        "iCloud gives this phone a password of its own, separate from yours.",
        "On a computer, open account.apple.com, then Sign-In and Security, then App-Specific Passwords.",
        "It is 16 letters with three hyphens. Type it here once, or scan a code made on that computer.",
    )
}

private fun daysAgo(at: Instant, now: Instant, zone: ZoneId): Long = ChronoUnit.DAYS.between(at.atZone(zone).toLocalDate(), now.atZone(zone).toLocalDate())
private fun Instant.format(pattern: String, zone: ZoneId): String = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH).format(atZone(zone))

private const val CHECKING = "Checking…"
private const val NOT_CHECKED = "Not checked yet"
private const val NO_SENDER = "No sender"
private const val NO_SUBJECT = "No subject"
private const val UNREADABLE_ROW = "This message couldn’t be read."
