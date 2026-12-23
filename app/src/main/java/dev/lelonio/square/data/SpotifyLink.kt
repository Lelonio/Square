package dev.lelonio.square.data

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Turns a link somebody shared into the URI the app works in.
 *
 * Spotify hands out the same thing in three shapes: its own `spotify:` scheme,
 * the web address of the page, and the web address with a language in front of
 * it. All three name the same track, and the app only ever speaks the first.
 */
object SpotifyLink {

    /**
     * The `spotify:` URI a link points at, or null if it points at nothing this
     * app can open.
     *
     * Deliberately strict about the kinds it accepts. A share sheet will hand
     * over a search page, a concert listing or somebody's profile just as
     * readily as a track, and an app that answered those with a blank page
     * would be worse at handling links than the browser it took them from.
     */
    fun parse(uri: Uri?): String? {
        val raw = uri?.toString().orEmpty()
        if (raw.isEmpty()) return null

        if (uri?.scheme.equals("spotify", ignoreCase = true)) {
            // Already in hand. Query strings ride along on shared links —
            // `?si=` is on every one of them — and mean nothing here.
            return raw.substringBefore('?').takeIf { it.isKind() }
        }

        val host = uri?.host?.lowercase()
        if (host != "open.spotify.com" && host != "link.tospotify.com") return null

        // "intl-it" and friends sit in front of the path on a shared link, and
        // a user's own playlist link still carries the old `/user/<id>` prefix.
        val parts = uri.pathSegments
            .filter { it.isNotEmpty() && !it.startsWith("intl-") }
        val kind = parts.getOrNull(parts.size - 2) ?: return null
        val id = parts.lastOrNull()?.substringBefore('?') ?: return null
        if (id.isEmpty()) return null

        return "spotify:$kind:$id".takeIf { it.isKind() }
    }

    /** Whether [uri] is one of the short links, which say nothing of where they lead. */
    fun isShort(uri: Uri?): Boolean = uri?.host?.lowercase() in SHORT && parse(uri) == null

    /** The one Spotify's app shares now, and the one it shared before, long gone. */
    private val SHORT = setOf("spotify.link", "link.tospotify.com")

    /**
     * The page a short link leads to, or null when nobody would say.
     *
     * Asked of the link itself, as a browser on a computer: on a phone it
     * answers with a page that opens Spotify's app, or the store. The address
     * is where the asking ends up, or is written in the page it ends at.
     */
    suspend fun follow(client: okhttp3.OkHttpClient, uri: Uri): Uri? = withContext(Dispatchers.IO) {
        runCatching {
            val request = okhttp3.Request.Builder()
                .url(uri.buildUpon().scheme("https").build().toString())
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()
            client.newCall(request).execute().use { answer ->
                val ended = Uri.parse(answer.request.url.toString())
                if (parse(ended) != null) return@use ended
                PAGE.find(answer.peekBody(PAGE_BYTES).string())?.let { Uri.parse(it.value) }
            }
        }.onFailure { android.util.Log.w("SpotifyLink", "short link not followed: ${it.message}") }.getOrNull()
    }

    private val PAGE = Regex("""https://open\.spotify\.com/(?:intl-[a-zA-Z-]+/)?(?:track|episode|album|playlist|artist|show|socialsession)/[A-Za-z0-9]+""")
    private const val PAGE_BYTES = 512L * 1024

    /** Whether this is one of the pages the app has somewhere to put. */
    private fun String.isKind(): Boolean =
        KINDS.any { startsWith("spotify:$it:") }

    private val KINDS = listOf("track", "episode", "album", "playlist", "artist", "show", "socialsession")
}
