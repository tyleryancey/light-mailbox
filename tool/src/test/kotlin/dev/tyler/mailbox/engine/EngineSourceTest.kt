package dev.tyler.mailbox.engine

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Rules about the source itself. The engine must run on a plain JVM, and the one mistake that would
 * send a password to the wrong server must not be possible to make by accident.
 */
class EngineSourceTest {

    private val mainRoot = File("src/main/kotlin")
    private val enginePath = "dev/tyler/mailbox/engine/"

    private fun violationsIn(path: String, text: String): List<String> {
        val found = ArrayList<String>()
        if (SEPARATE_SNI.containsMatchIn(text)) found.add("$path sets or names the separate SNI list")
        if (!path.startsWith(enginePath)) return found
        if (PLATFORM.containsMatchIn(text)) found.add("$path names an Android or Compose package")
        if (TLS.containsMatchIn(text) && path != enginePath + "net/Dialer.kt") found.add("$path uses TLS outside the dialer")
        return found
    }

    @Test
    fun theRealSourceKeepsTheRules() {
        val files = mainRoot.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        val engine = files.filter { it.relativeTo(mainRoot).invariantSeparatorsPath.startsWith(enginePath) }
        assertTrue(engine.isNotEmpty(), "there is engine source to check under ${mainRoot.absolutePath}")
        val found = files.flatMap { violationsIn(it.relativeTo(mainRoot).invariantSeparatorsPath, it.readText()) }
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
            assertEquals(1, violationsIn(path, "parameters.serverNames = names").size, path)
        }
    }

    @Test
    fun tlsOutsideTheDialerIsCaught() {
        val line = "import javax.net.ssl.SSLSocket"
        assertEquals(1, violationsIn(enginePath + "imap/Session.kt", line).size, "a second user of TLS")
        assertEquals(emptyList(), violationsIn(enginePath + "net/Dialer.kt", line), "the dialer may")
    }

    private companion object {
        val PLATFORM = Regex("""\bandroidx?\.""")
        val SEPARATE_SNI = Regex("""\b(serverNames|SNIHostName|SNIServerName)\b""")
        val TLS = Regex("""\bjavax\.net\b""")
    }
}
