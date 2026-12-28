package androidx.core.text

object HtmlCompat {
    const val FROM_HTML_MODE_LEGACY = 0
    const val FROM_HTML_MODE_COMPACT = 63
    fun fromHtml(source: String, flags: Int): CharSequence = android.text.Html.fromHtml(source, flags)
}
