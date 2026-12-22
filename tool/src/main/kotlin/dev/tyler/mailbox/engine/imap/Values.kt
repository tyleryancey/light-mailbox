package dev.tyler.mailbox.engine.imap

import dev.tyler.mailbox.engine.Limits
import dev.tyler.mailbox.engine.MailFailure

/** The data inside a response: words, strings, NIL and parenthesised lists. */
sealed interface Value {
    data object Nil : Value

    /** An atom, a number, or a section name such as BODY[1.2]<0>. */
    class Word(val text: String) : Value

    /** A quoted string or a literal, as bytes: what they mean depends on where they stand. */
    class Text(val bytes: ByteArray) : Value {
        fun latin1(): String = String(bytes, Charsets.ISO_8859_1)
    }

    class Group(val items: List<Value>) : Value
}

fun Value.asNumber(): Long? = (this as? Value.Word)?.let { unsigned32(it.text) }

/** A string or a bare word as text, or null for NIL and lists. */
fun Value.asText(): String? = when (this) {
    is Value.Text -> latin1()
    is Value.Word -> text
    else -> null
}

/** Reads every value in [data] from character [from] on. Throws [MailFailure.Unreadable] and nothing else. */
fun readValues(data: Data, from: Int): List<Value> = ValueReader(data, from).all()

private class ValueReader(data: Data, private var at: Int) {
    private val text = data.text
    private val literals = data.literals.iterator()

    fun all(): List<Value> {
        val values = ArrayList<Value>()
        while (skipSpaces()) values.add(value(depth = 0))
        return values
    }

    /** False at the end of the text. */
    private fun skipSpaces(): Boolean {
        while (at < text.length && text[at] == ' ') at += 1
        return at < text.length
    }

    private fun value(depth: Int): Value = when (text[at]) {
        '(' -> group(depth + 1)
        ')' -> throw MailFailure.Unreadable("a list closed twice")
        '"' -> quotedString()
        '{' -> literal()
        else -> word()
    }

    private fun group(depth: Int): Value {
        if (depth > Limits.NESTING) throw MailFailure.Unreadable("lists nested too deep")
        at += 1
        val items = ArrayList<Value>()
        while (skipSpaces()) {
            if (text[at] == ')') {
                at += 1
                return Value.Group(items)
            }
            items.add(value(depth))
        }
        throw MailFailure.Unreadable("a list not closed")
    }

    private fun quotedString(): Value {
        val content = StringBuilder()
        at += 1
        while (at < text.length) {
            var c = text[at++]
            if (c == '"') return Value.Text(content.toString().toByteArray(Charsets.ISO_8859_1))
            if (c == '\\' && at < text.length) c = text[at++]
            content.append(c)
        }
        throw MailFailure.Unreadable("a string not closed")
    }

    private fun literal(): Value {
        val close = text.indexOf('}', at)
        val size = if (close < 0) null else text.substring(at + 1, close).removeSuffix("+").toIntOrNull()
        if (size == null || !literals.hasNext()) throw MailFailure.Unreadable("a literal without its data")
        val bytes = literals.next()
        if (bytes.size != size) throw MailFailure.Unreadable("a literal of another size")
        at = close + 1
        return Value.Text(bytes)
    }

    private fun word(): Value {
        val start = at
        var inSection = false
        while (at < text.length) {
            val c = text[at]
            if (inSection) {
                if (c == ']') inSection = false
            } else if (c == '[') {
                inSection = text.substring(start, at).equals("BODY", ignoreCase = true)
            } else if (c == ' ' || c == '(' || c == ')') {
                break
            }
            at += 1
        }
        if (inSection) throw MailFailure.Unreadable("a section name not closed")
        val word = text.substring(start, at)
        return if (word.equals("NIL", ignoreCase = true)) Value.Nil else Value.Word(word)
    }
}
