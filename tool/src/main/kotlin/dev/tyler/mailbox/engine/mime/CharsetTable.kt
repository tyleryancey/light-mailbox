package dev.tyler.mailbox.engine.mime

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * [bytes] as text. [label] is whatever the message says its character set is. A label that is missing or not
 * in the table means UTF-8 if the bytes are valid UTF-8, and windows-1252 if not. With [cut], a character
 * whose last bytes are missing is left out.
 */
fun decodeText(bytes: ByteArray, label: String?, cut: Boolean = false): String {
    val clean = cleanLabel(label)
    // ASCII has no such bytes, so with one of them the label has said nothing.
    val name = if (clean in ASCII && bytes.any { it < 0 }) null else CHARSET_NAMES[clean]
    val text = if (name != null) {
        decode(bytes, name, cut, CodingErrorAction.REPLACE)
    } else {
        decode(bytes, "UTF-8", cut, CodingErrorAction.REPORT) ?: decode(bytes, "windows-1252", cut, CodingErrorAction.REPLACE)
    }
    return text.orEmpty().removePrefix("\uFEFF")
}

/** Without quotes, parameters or the language RFC 2231 allows after a "*". */
internal fun cleanLabel(label: String?): String =
    label.orEmpty().substringBefore(';').substringBefore('*').trim { it.isWhitespace() || it == '"' || it == '\'' }.lowercase()

/** Null when the bytes are malformed and [onError] is to report it. */
private fun decode(bytes: ByteArray, name: String, cut: Boolean, onError: CodingErrorAction): String? {
    val decoder = Charset.forName(name).newDecoder().onMalformedInput(onError).onUnmappableCharacter(onError)
    val out = CharBuffer.allocate((bytes.size * decoder.maxCharsPerByte().toDouble()).toInt() + 16)
    if (decoder.decode(ByteBuffer.wrap(bytes), out, !cut).isError) return null
    // Android's decoder reports a character broken off at the end only here.
    if (!cut && decoder.flush(out).isError) return null
    out.flip()
    return out.toString()
}

private val ASCII = setOf("us-ascii", "ascii", "ansi_x3.4-1968", "iso646-us")

/**
 * Every label the tool knows, and the one decoder it uses for each. A platform's own lookup is never asked
 * about a label: it differs between a desktop and the phone, and a message must not choose what gets loaded.
 */
internal val CHARSET_NAMES: Map<String, String> = HashMap<String, String>().apply {
    fun read(name: String, vararg labels: String) = labels.forEach { put(it, name) }
    read("UTF-8", "utf-8", "utf8", "unicode-1-1-utf-8")
    // Mail that claims the first two often holds the third, which is the same but for 32 more characters.
    read("windows-1252", "iso-8859-1", "iso8859-1", "iso_8859-1", "latin1", "l1", "cp819")
    for (label in ASCII) read("windows-1252", label)
    read("windows-1252", "windows-1252", "cp1252", "cp-1252", "x-cp1252")
    for (n in listOf(2, 3, 4, 5, 6, 7, 8, 13, 15)) read("ISO-8859-$n", "iso-8859-$n", "iso8859-$n", "iso_8859-$n")
    read("ISO-8859-2", "latin2")
    read("ISO-8859-15", "latin9", "latin-9")
    read("ISO-8859-6", "iso-8859-6-i", "iso-8859-6-e")
    read("ISO-8859-8", "iso-8859-8-i", "iso-8859-8-e")
    read("windows-1254", "iso-8859-9", "iso8859-9", "iso_8859-9", "latin5")
    for (n in listOf(1250, 1251, 1253, 1254, 1255, 1256, 1257, 1258)) read("windows-$n", "windows-$n", "cp$n", "x-cp$n")
    read("KOI8-R", "koi8-r", "koi8r", "koi8")
    read("KOI8-U", "koi8-u")
    read("TIS-620", "tis-620", "iso-8859-11", "windows-874")
    read("GBK", "gb2312", "gb_2312-80", "gbk", "x-gbk", "cp936", "ms936", "euc-cn")
    read("GB18030", "gb18030")
    read("Big5", "big5", "big-5", "x-x-big5", "cp950")
    read("Big5-HKSCS", "big5-hkscs")
    read("windows-31j", "shift_jis", "shift-jis", "sjis", "x-sjis", "ms_kanji", "windows-31j", "cp932")
    read("EUC-JP", "euc-jp", "x-euc-jp")
    read("ISO-2022-JP", "iso-2022-jp")
    read("windows-949", "euc-kr", "ks_c_5601-1987", "ks_c_5601-1989", "ksc5601", "ksc_5601", "korean", "windows-949", "cp949")
    read("ISO-2022-KR", "iso-2022-kr")
    read("UTF-16", "utf-16")
    read("UTF-16LE", "utf-16le")
    read("UTF-16BE", "utf-16be")
}
