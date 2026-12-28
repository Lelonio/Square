package android.net

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

class Uri private constructor(private val text: String) {
    private val parsed by lazy { runCatching { URI(text) }.getOrNull() }
    val scheme: String? get() = text.substringBefore(':', "").ifEmpty { null }
    val host: String? get() = parsed?.host
    val path: String? get() = parsed?.path
    val query: String? get() = parsed?.query
    val pathSegments: List<String> get() = path.orEmpty().split('/').filter { it.isNotEmpty() }
    val lastPathSegment: String? get() = pathSegments.lastOrNull()

    fun getQueryParameter(key: String): String? = parsed?.rawQuery?.split('&')
        ?.firstOrNull { it.substringBefore('=') == key }
        ?.let { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }

    class Builder internal constructor(private var text: String) {
        fun appendQueryParameter(key: String, value: String) = apply {
            text += (if ('?' in text) "&" else "?") + encode(key) + "=" + encode(value)
        }
        fun build() = Uri.parse(text)
    }

    fun buildUpon() = Builder(text)

    override fun toString() = text
    override fun equals(other: Any?) = other is Uri && other.text == text
    override fun hashCode() = text.hashCode()

    companion object {
        @JvmField val EMPTY = Uri("")
        @JvmStatic fun parse(text: String) = Uri(text)
        @JvmStatic fun fromParts(scheme: String, part: String, fragment: String?) = Uri("$scheme:$part")
        @JvmStatic fun fromFile(file: File) = Uri(file.toURI().toString())
        @JvmStatic fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")
        @JvmStatic fun decode(text: String): String = URLDecoder.decode(text, "UTF-8")
    }
}
