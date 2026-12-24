package dev.lelonio.square.data

private val MARKUP = Regex("<[^>]+>")
private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,6});")

private val NAMED = mapOf(
    "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ",
    "ndash" to "–", "mdash" to "—", "hellip" to "…", "copy" to "©", "reg" to "®", "trade" to "™",
    "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»",
)

/**
 * A text a service sends as HTML, as text: the markup goes, and `&#39;` is the
 * apostrophe it stands for. The line breaks between paragraphs stay, which
 * Android's own reader of HTML would run together.
 */
internal fun plainText(html: String): String =
    html.replace(MARKUP, "").replace(ENTITY) { found ->
        val name = found.groupValues[1]
        val code = when {
            name.startsWith("#x", ignoreCase = true) -> name.drop(2).toInt(16)
            name.startsWith("#") -> name.drop(1).toInt()
            else -> return@replace NAMED[name] ?: found.value
        }
        if (Character.isValidCodePoint(code) && code != 0) String(Character.toChars(code)) else found.value
    }.trim()
