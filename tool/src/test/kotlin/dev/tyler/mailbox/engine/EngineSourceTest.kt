package dev.tyler.mailbox.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rules about the source itself. The engine must run on a plain JVM. Only the dialer opens a socket, so
 * the host name check has one place to be right, and nothing sets the separate SNI name that would
 * replace the checked name on Android. A character set's label comes from a stranger's message, so only the
 * table may turn one into a decoder. That the dialer asks for the check is for its own tests to show.
 */
class EngineSourceTest {

    private val mainRoot = File("src/main")
    private val enginePath = "dev/tyler/mailbox/engine/"

    /** [path] is relative to src/main/kotlin, or to src/main for a file in another folder. */
    private fun violationsIn(path: String, text: String): List<String> {
        val found = ArrayList<String>()
        if (SEPARATE_SNI.containsMatchIn(text)) found.add("$path sets or names the separate SNI list")
        if (SOCKETS.containsMatchIn(text) && path != enginePath + "net/Dialer.kt") found.add("$path uses sockets outside the dialer")
        if (CHARSET_LOOKUP.containsMatchIn(text) && path != enginePath + "mime/CharsetTable.kt") found.add("$path looks up a character set outside the table")
        val isEngine = path.startsWith(enginePath) || ENGINE_PACKAGE.containsMatchIn(text)
        if (isEngine && PLATFORM.containsMatchIn(text)) found.add("$path names an Android or Compose package")
        return found
    }

    private fun pathOf(file: File): String = file.relativeTo(mainRoot).invariantSeparatorsPath.removePrefix("kotlin/")

    @Test
    fun theRealSourceKeepsTheRules() {
        val files = mainRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val engine = files.filter { pathOf(it).startsWith(enginePath) }
        assertTrue(engine.isNotEmpty(), "there is engine source to check under ${mainRoot.absolutePath}")
        val found = files.flatMap { violationsIn(pathOf(it), it.readText()) }
        assertEquals(emptyList(), found, "source rules")
    }

    @Test
    fun anAndroidOrComposeNameInTheEngineIsCaught() {
        for (line in listOf("import android.util.Log", "import androidx.room.Entity", "val x = android.os.Build.MODEL")) {
            assertEquals(1, violationsIn(enginePath + "imap/Wire.kt", line).size, line)
        }
        assertEquals(emptyList(), violationsIn("dev/tyler/mailbox/ui/Home.kt", "import android.util.Log"), "screens may")
    }

    @Test
    fun aSeparateSniNameIsCaughtAnywhere() {
        for (path in listOf(enginePath + "net/Dialer.kt", "dev/tyler/mailbox/data/Repo.kt")) {
            for (line in listOf("parameters.serverNames = names", "parameters.setServerNames(emptyList())", "SNIHostName(host)")) {
                assertEquals(1, violationsIn(path, line).size, "$path: $line")
            }
        }
    }

    @Test
    fun aSocketOutsideTheDialerIsCaughtAnywhere() {
        for (line in listOf("import javax.net.ssl.SSLSocketFactory", "import java.net.Socket")) {
            for (path in listOf(enginePath + "imap/Session.kt", "dev/tyler/mailbox/data/MailRepository.kt")) {
                assertEquals(1, violationsIn(path, line).size, "$path: $line")
            }
            assertEquals(emptyList(), violationsIn(enginePath + "net/Dialer.kt", line), "the dialer may")
        }
    }

    @Test
    fun aCharacterSetLookedUpOutsideTheTableIsCaught() {
        for (line in listOf("Charset.forName(label)", "String(bytes, charset(label))", "Charset.isSupported(label)", "text.toByteArray(charset(name))")) {
            assertEquals(1, violationsIn(enginePath + "mime/Words2047.kt", line).size, line)
            assertEquals(emptyList(), violationsIn(enginePath + "mime/CharsetTable.kt", line), "the table may")
        }
        assertEquals(emptyList(), violationsIn(enginePath + "mime/BodyPlan.kt", "val charset: String? = parameters[\"charset\"]"), "a label is only a word")
    }

    @Test
    fun anEngineFileInAnotherFolderIsStillEngine() {
        val text = "package dev.tyler.mailbox.engine.imap\n\nimport android.util.Log\n"
        assertEquals(1, violationsIn("somewhere/else/Wire.kt", text).size, "judged by its package line too")
    }

    private companion object {
        val PLATFORM = Regex("""\bandroidx?\.""")
        val SEPARATE_SNI = Regex("serverNames|SNIHostName|SNIServerName", RegexOption.IGNORE_CASE)
        val SOCKETS = Regex("""\bjavax?\.net\b""")
        val CHARSET_LOOKUP = Regex("""\bCharset\.(forName|isSupported|availableCharsets)\b|\bcharset\(""")
        val ENGINE_PACKAGE = Regex("""(?m)^package dev\.tyler\.mailbox\.engine\b""")
    }
}
