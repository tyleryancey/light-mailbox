package dev.tyler.mailbox.engine.mime

/**
 * Joins the lines of format=flowed text (RFC 3676): one that ends in a space goes on in the next, if both are
 * quoted to the same depth. [delSp] says that space is not part of the text. Lines end in a line feed.
 */
fun unflow(text: String, delSp: Boolean): String {
    val out = StringBuilder(text.length)
    var openDepth = -1
    for ((i, line) in text.split('\n').withIndex()) {
        val depth = line.indexOfFirst { it != '>' }.let { if (it < 0) line.length else it }
        // A space in front was put there to protect the line, or to set it off from the quote marks.
        val content = line.substring(depth).removePrefix(" ")
        val isSignature = content == "-- "
        if (openDepth == depth && !isSignature) {
            if (delSp) out.setLength(out.length - 1)
        } else {
            if (i > 0) out.append('\n')
            repeat(depth) { out.append('>') }
            if (depth > 0 && content.isNotEmpty()) out.append(' ')
        }
        out.append(content)
        openDepth = if (content.endsWith(' ') && !isSignature) depth else -1
    }
    return out.toString()
}
