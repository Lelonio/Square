package dev.lelonio.square.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.lelonio.square.nativecore.NativeBridge
import dev.lelonio.square.nativecore.NativeEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.net.URI

/** What the window shows. Changed on the UI thread only. */
class AppState(private val scope: CoroutineScope) {
    var signedIn by mutableStateOf(false)
    var busy by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var playlists by mutableStateOf(listOf<Playlist>())
    var shown by mutableStateOf(listOf<Track>())
    var title by mutableStateOf("Choose a playlist, or search")
    private var shownContext = ""

    private val known = mutableMapOf<String, Track>()
    var current by mutableStateOf<Track?>(null)
    var playing by mutableStateOf(false)
    var positionMs by mutableStateOf(0L)
    var shuffle by mutableStateOf(false)
    var volume by mutableStateOf(1f)

    private val events = NativeEvents { kind, uri, position ->
        scope.launch {
            when (kind) {
                "playing", "paused", "loading", "position", "seeked", "position_correction" -> {
                    known[uri]?.let { current = it }
                    if (kind == "playing") playing = true
                    if (kind == "paused") playing = false
                    if (kind != "loading") positionMs = position else positionMs = 0
                }
                "stopped" -> playing = false
                "unavailable" -> error = "That song is not available"
                "key_refused" -> error = "Spotify refused to unlock this song for this account"
            }
        }
    }

    /** Runs [work] off the UI thread and shows what went wrong, if anything did. */
    private fun <T> run(label: String?, work: () -> T, done: (T) -> Unit = {}) {
        scope.launch {
            busy = label ?: busy
            error = null
            try {
                done(withContext(Dispatchers.IO) { work() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.message ?: e.toString()
            } finally {
                if (label != null) busy = null
            }
        }
    }

    fun signIn() = run("Waiting for you to sign in in your browser…", {
        Spotify.start(if (Spotify.hasSavedSignIn) "" else SpotifyLogin.authorize(), events)
        Spotify.playlists()
    }) {
        playlists = it
        signedIn = true
    }

    fun open(playlist: Playlist) = run("Loading ${playlist.name}…", { Spotify.tracks(playlist) }) {
        show(playlist.name, it, playlist.uri)
    }

    fun search(term: String) {
        if (term.isBlank()) return
        run("Searching…", { Spotify.search(term) }) { show("Results for “$term”", it, "") }
    }

    private fun show(name: String, tracks: List<Track>, context: String) {
        title = name
        shown = tracks
        shownContext = context
    }

    fun play(index: Int) {
        val queue = shown
        val context = shownContext
        queue.forEach { known[it.uri] = it }
        current = queue[index]
        run(null, { Spotify.play(queue, index, context) })
    }

    fun toggle() = run(null, { if (playing) NativeBridge.nativePause() else NativeBridge.nativePlay() })
    fun next() = run(null, { NativeBridge.nativeNext() })
    fun previous() = run(null, { NativeBridge.nativePrevious() })
    fun seek(ms: Long) {
        positionMs = ms
        run(null, { NativeBridge.nativeSeek(ms) })
    }

    fun toggleShuffle() {
        shuffle = !shuffle
        val on = shuffle
        run(null, { NativeBridge.nativeSetShuffle(on) })
    }

    fun applyVolume() {
        val level = (volume * 65535).toInt()
        run(null, { NativeBridge.nativeSetVolume(level) })
    }

    fun signOut() = run("Signing out…", { Spotify.signOut() }) {
        signedIn = false
        playlists = emptyList()
        shown = emptyList()
        current = null
        playing = false
    }
}

fun main() = application {
    val scope = rememberCoroutineScope()
    val state = remember { AppState(scope) }
    Window(
        onCloseRequest = {
            // Told to Spotify, so the account stops listing this computer.
            if (state.signedIn) runBlocking(Dispatchers.IO) { runCatching { NativeBridge.nativeShutdown() } }
            exitApplication()
        },
        title = "Square",
        state = rememberWindowState(size = DpSize(1100.dp, 750.dp)),
    ) {
        MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF1ED760))) {
            Surface(Modifier.fillMaxSize()) { App(state) }
        }
    }
    LaunchedEffect(Unit) { if (Spotify.hasSavedSignIn) state.signIn() }
    // The engine reports the position once a second; this keeps the bar moving between.
    LaunchedEffect(state.playing) {
        while (state.playing) {
            delay(250)
            state.positionMs += 250
        }
    }
}

@Composable
private fun App(state: AppState) {
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.signedIn) Library(state) else SignIn(state)
        }
        state.busy?.let {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(it, Modifier.padding(8.dp))
        }
        state.error?.let { Text(it, Modifier.padding(8.dp), color = MaterialTheme.colorScheme.error) }
        if (state.current != null) PlayerBar(state)
    }
}

@Composable
private fun SignIn(state: AppState) {
    Column(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("Square", style = MaterialTheme.typography.displayMedium)
        Text("An unofficial Spotify client. Needs Spotify Premium.", Modifier.padding(12.dp))
        Button(onClick = state::signIn, enabled = state.busy == null) { Text("Sign in with Spotify") }
    }
}

@Composable
private fun Library(state: AppState) {
    var term by remember { mutableStateOf("") }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(250.dp).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainer)) {
            LazyColumn(Modifier.weight(1f)) {
                items(state.playlists) { playlist ->
                    Text(
                        playlist.name,
                        Modifier.fillMaxWidth().clickable { state.open(playlist) }.padding(16.dp, 10.dp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(onClick = state::signOut, Modifier.padding(8.dp)) { Text("Sign out") }
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            OutlinedTextField(
                term,
                { term = it },
                Modifier.fillMaxWidth().padding(top = 12.dp).onKeyEvent {
                    if (it.key == Key.Enter) state.search(term)
                    false
                },
                placeholder = { Text("Search songs, then press Enter") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                singleLine = true,
            )
            Text(state.title, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.titleLarge)
            LazyColumn {
                itemsIndexed(state.shown) { index, track ->
                    Row(
                        Modifier.fillMaxWidth().clickable { state.play(index) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(track.artworkUrl, 44)
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(
                                track.name,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = if (track.uri == state.current?.uri) MaterialTheme.colorScheme.primary
                                else Color.Unspecified,
                            )
                            Text(track.artist, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(time(track.durationMs), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerBar(state: AppState) {
    val track = state.current ?: return
    var dragged by remember { mutableStateOf<Float?>(null) }
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(track.artworkUrl, 64)
        Column(Modifier.width(200.dp).padding(horizontal = 12.dp)) {
            Text(track.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(track.artist, maxLines = 1, style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            Row {
                IconButton(onClick = state::toggleShuffle) {
                    Icon(
                        Icons.Default.Shuffle, "Shuffle",
                        tint = if (state.shuffle) MaterialTheme.colorScheme.primary else LocalContentColor.current,
                    )
                }
                IconButton(onClick = state::previous) { Icon(Icons.Default.SkipPrevious, "Previous") }
                IconButton(onClick = state::toggle) {
                    Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause")
                }
                IconButton(onClick = state::next) { Icon(Icons.Default.SkipNext, "Next") }
            }
            val length = track.durationMs.coerceAtLeast(1)
            Row(verticalAlignment = Alignment.CenterVertically) {
                val at = dragged?.toLong() ?: state.positionMs.coerceAtMost(length)
                Text(time(at), style = MaterialTheme.typography.bodySmall)
                Slider(
                    value = at.toFloat(),
                    onValueChange = { dragged = it },
                    onValueChangeFinished = {
                        dragged?.let { state.seek(it.toLong()) }
                        dragged = null
                    },
                    valueRange = 0f..length.toFloat(),
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                Text(time(length), style = MaterialTheme.typography.bodySmall)
            }
        }
        Icon(Icons.Default.VolumeUp, "Volume", Modifier.padding(start = 16.dp))
        Slider(
            value = state.volume,
            onValueChange = { state.volume = it },
            onValueChangeFinished = state::applyVolume,
            modifier = Modifier.width(120.dp).padding(start = 8.dp),
        )
    }
}

private val covers = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

@Composable
private fun Cover(url: String?, size: Int) {
    val image by produceState(url?.let(covers::get), url) {
        value = url?.let(covers::get)
        if (value == null && url != null) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = URI(url).toURL().readBytes()
                    org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap().also { covers[url] = it }
                }.getOrNull()
            }
        }
    }
    val shape = Modifier.size(size.dp).clip(RoundedCornerShape(6.dp))
    image?.let { Image(it, null, shape) } ?: Box(shape.background(MaterialTheme.colorScheme.surfaceVariant))
}

private fun time(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
