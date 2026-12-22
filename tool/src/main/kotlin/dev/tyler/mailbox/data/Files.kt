package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.mime.Attached
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/*
 * What is stored about the files of a message: one line for each, its fields between tabs. A sender chooses most of
 * them, so whatever could pass for a tab or a line end is taken out first.
 */

fun List<Attached>.stored(): String = joinToString("\n") { file ->
    listOf(file.section, file.name, file.type, file.encoding, "${file.encodedSize}", file.charset.orEmpty(), if (file.inPage) "1" else "0")
        .joinToString("\t") { field -> field.filterNot(Char::isISOControl) }
}

fun storedFiles(text: String): List<Attached> = text.split('\n').mapNotNull { line ->
    val fields = line.split('\t')
    if (fields.size != 7) null else Attached(fields[0], fields[1], fields[2], fields[3], fields[4].toLongOrNull() ?: 0, fields[5].ifEmpty { null }, fields[6] == "1")
}

/** Where a fetched file is while it is looked at. It has a number for a name there, never the one its sender gave it. */
class Shelf(private val folder: File) {
    private val last = AtomicInteger()

    /** For when the tool starts: whatever is here was left by one that was ended. */
    fun clear() {
        folder.deleteRecursively()
    }

    fun next(): File = File(folder.apply { mkdirs() }, "${last.incrementAndGet()}")
}

/** What came of fetching a file. */
sealed interface Fetching {
    /** Whoever asked for it deletes it. */
    class Here(val file: File) : Fetching

    /** The message is not in the inbox any more. */
    data object Gone : Fetching
    data object TooLarge : Fetching

    /** The phone would not store it. */
    data object NotStored : Fetching
    class Failed(val problem: Problem, val words: String?) : Fetching
}
