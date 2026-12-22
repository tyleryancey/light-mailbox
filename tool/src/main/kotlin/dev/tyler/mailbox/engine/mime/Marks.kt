package dev.tyler.mailbox.engine.mime

/**
 * Which way of reading made a stored text. Raise it when the reading gets better: texts made by an older one are
 * fetched again at the next check.
 */
const val TEXT_READER = 1

/*
 * Bold and headings travel inside the text, as control characters. No message can bring its own: both ways of
 * reading take control characters out first.
 */
internal const val HEADING = '\u0001'
internal const val BOLD = '\u0002'
internal const val PLAIN = '\u0003'

/** A text without its marks, and where they were. Runs do not overlap. */
class Marked(val text: String, val runs: List<Run>) {
    data class Run(val start: Int, val end: Int, val isHeading: Boolean)
}

/** A run lasts to the next mark or, since a long text is cut anywhere, to the end. */
fun readMarks(text: String): Marked {
    val out = StringBuilder(text.length)
    val runs = ArrayList<Marked.Run>()
    var mark = PLAIN
    var start = 0
    fun endRun() {
        if (mark != PLAIN && out.length > start) runs.add(Marked.Run(start, out.length, mark == HEADING))
    }
    for (c in text) {
        if (c == HEADING || c == BOLD || c == PLAIN) {
            endRun()
            mark = c
            start = out.length
        } else {
            out.append(c)
        }
    }
    endRun()
    return Marked(out.toString(), runs)
}
