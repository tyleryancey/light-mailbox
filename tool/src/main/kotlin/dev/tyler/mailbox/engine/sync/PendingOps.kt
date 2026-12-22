package dev.tyler.mailbox.engine.sync

import dev.tyler.mailbox.engine.Limits
import java.time.Instant

/** A change to one message. Of two that are [about] the same thing, only the later one matters. */
enum class Change(internal val about: Subject) {
    MARK_READ(Subject.READ),
    MARK_UNREAD(Subject.READ),
    FLAG(Subject.FLAG),
    UNFLAG(Subject.FLAG),
    ARCHIVE(Subject.PLACE),
    TRASH(Subject.PLACE);

    internal enum class Subject { READ, FLAG, PLACE }

    val isMove: Boolean get() = about == Subject.PLACE
}

/** A change waiting to be sent. [uidValidity] is the mailbox's when it was made; under another, [uid] means another message. */
data class PendingOp(val uid: Long, val uidValidity: Long, val change: Change, val createdAt: Instant, val dueAt: Instant)

/** Adds a change made [now]. A move is held a while, so that it can be taken back before anything is sent. */
fun enqueue(queue: List<PendingOp>, uid: Long, uidValidity: Long, change: Change, now: Instant): List<PendingOp> =
    queue.filterNot { it.uid == uid && it.change.about == change.about } +
        PendingOp(uid, uidValidity, change, now, if (change.isMove) now.plusMillis(Limits.HOLD_MS) else now)

/** What may be sent, in the order it was asked for. */
fun dueOps(queue: List<PendingOp>, now: Instant): List<PendingOp> = queue.filter { isDue(it, now) }

fun canUndo(queue: List<PendingOp>, uid: Long, now: Instant): Boolean = queue.any { isHeld(it, uid, now) }

/** Takes back a held move of [uid]. One that is due stays: it may be on its way already. */
fun undo(queue: List<PendingOp>, uid: Long, now: Instant): List<PendingOp> = queue.filterNot { isHeld(it, uid, now) }

/** Ends the offer to undo, as leaving the list does. */
fun releaseHeld(queue: List<PendingOp>, now: Instant): List<PendingOp> = queue.map { if (isDue(it, now)) it else it.copy(dueAt = now) }

private fun isHeld(op: PendingOp, uid: Long, now: Instant): Boolean = op.uid == uid && op.change.isMove && !isDue(op, now)

/** One made well in the future means the clock was set back. It is not held for however long that was. */
private fun isDue(op: PendingOp, now: Instant): Boolean =
    !op.change.isMove || now >= op.dueAt || now < op.createdAt.minusMillis(Limits.HOLD_MS)
