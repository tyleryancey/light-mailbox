package dev.tyler.mailbox.engine.account

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.Provider
import java.io.ByteArrayOutputStream

/** What a scanned code fills in: what would otherwise have been typed, and nothing more. */
class AccountCode(val provider: Provider, val address: String, val password: String)

/**
 * Reads "mailbox-account:1?p=gmail&u=user%40example.com&s=password", as tools/account-code.sh draws it. Null for
 * anything else at all: a code cannot name a server or change a setting.
 */
fun parseAccountCode(text: String): AccountCode? {
    if (text.length > Limits.ACCOUNT_CODE_CHARS || !text.startsWith(PREFIX)) return null
    val fields = text.substring(PREFIX.length).split('&').map { it.substringBefore('=') to it.substringAfter('=', "") }
    if (fields.map { it.first }.sorted() != listOf("p", "s", "u")) return null
    val values = fields.toMap()
    val provider = when (values["p"]) {
        "gmail" -> Provider.GMAIL
        "icloud" -> Provider.ICLOUD
        else -> return null
    }
    val address = percentDecoded(values.getValue("u"))?.let(::cleanAddress) ?: return null
    val password = percentDecoded(values.getValue("s"))?.takeIf { it.none(Char::isISOControl) }?.let(::cleanPassword) ?: return null
    return AccountCode(provider, address, password)
}

/** Null when [text] holds a character the helper would have encoded, or a "%" without two hex digits, or bytes that are not UTF-8. */
private fun percentDecoded(text: String): String? {
    if (text.any { it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' && it !in "-._~+%" }) return null
    val out = ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        if (text[i] == '%') {
            val code = text.substring(i + 1, minOf(i + 3, text.length)).takeIf { it.length == 2 && it.all { c -> c.digitToIntOrNull(16) != null } } ?: return null
            out.write(code.toInt(16))
            i += 3
        } else {
            out.write(text[i].code)
            i += 1
        }
    }
    return String(out.toByteArray(), Charsets.UTF_8).takeIf { '\uFFFD' !in it }
}

private const val PREFIX = "mailbox-account:1?"
