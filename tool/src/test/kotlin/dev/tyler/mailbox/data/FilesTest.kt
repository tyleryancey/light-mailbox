package dev.tyler.mailbox.data

import dev.tyler.mailbox.engine.mime.Attached
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FilesTest {

    @Test
    fun filesAreStoredAsTheyWere() {
        val files = listOf(Attached("2", "a, b.jpg", "image/jpeg", "base64", 5_000_000_000, null, true), Attached("1.3", "", "text/csv", "7bit", 0, "utf-8"))
        assertEquals(files, storedFiles(files.stored()), "both")
        assertEquals(emptyList(), storedFiles(emptyList<Attached>().stored()), "none")
    }

    /** All of it is the sender's to choose. */
    @Test
    fun noFileCanPassForAnother() {
        val sly = Attached("2", "a\tb\n9\tevil", "text/pl\nain", "7bit", 5, "utf\t8")
        assertEquals(listOf(sly.copy(name = "ab9evil", type = "text/plain", charset = "utf8")), storedFiles(listOf(sly).stored()), "one file, without what would divide it")
        assertEquals(emptyList(), storedFiles("nonsense\n1\t2"), "what cannot be read is no file")
    }

    @Test
    fun theShelfIsEmptiedAtTheStart() {
        val folder = createTempDirectory("shelf").toFile()
        val shelf = Shelf(folder.resolve("opened"))
        val first = shelf.next().apply { writeText("a") }
        val second = shelf.next().apply { writeText("b") }
        assertEquals("a" to "b", first.readText() to second.readText(), "two places")
        Shelf(folder.resolve("opened")).clear()
        assertFalse(first.exists() || second.exists(), "gone")
        assertTrue(folder.exists(), "and nothing beside them")
        folder.deleteRecursively()
    }
}
