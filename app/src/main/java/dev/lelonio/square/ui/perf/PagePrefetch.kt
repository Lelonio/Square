package dev.lelonio.square.ui.perf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay

/**
 * Asks ahead for the colour of the page behind a record or an artist that is on
 * screen, so that the page opens on its own colour.
 *
 * A record's page is the colour Apple's catalogue files for it, and that was
 * asked for only once the page had opened and its songs were in: a page never
 * opened before grew out of its cover in a stand-in colour and turned its own a
 * moment later. Asked while the tile is in front of the user, the answer is
 * there by the time it is touched.
 */
object PagePrefetch {
    /** Set by the view model: asks for one page's colour, once. */
    @Volatile
    var ask: ((uri: String, name: String) -> Unit)? = null
}

/**
 * Asks for [uri]'s colour once this has been on screen for a moment: a list
 * flung past asks for nothing.
 */
@Composable
fun PrefetchPageTint(uri: String?, name: String?) {
    if (uri == null || name.isNullOrBlank()) return
    if (!uri.startsWith("spotify:album:") && !uri.startsWith("spotify:artist:")) return
    LaunchedEffect(uri) {
        delay(DWELL_MS)
        PagePrefetch.ask?.invoke(uri, name)
    }
}

private const val DWELL_MS = 350L
