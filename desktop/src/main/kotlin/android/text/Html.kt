package android.text

/** Enough of HTML to show a playlist's description as words. */
object Html {
    const val FROM_HTML_MODE_LEGACY = 0
    const val FROM_HTML_MODE_COMPACT = 63

    @Suppress("UNUSED_PARAMETER")
    @JvmStatic
    fun fromHtml(source: String, flags: Int): CharSequence =
        source.replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]*>"), "")
            .replace(Regex("&#(x?)([0-9a-fA-F]+);")) {
                String(Character.toChars(it.groupValues[2].toInt(if (it.groupValues[1].isEmpty()) 10 else 16)))
            }
            .replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&nbsp;", " ").replace("&amp;", "&")
}
