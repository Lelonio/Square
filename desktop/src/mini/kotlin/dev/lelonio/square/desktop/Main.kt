package dev.lelonio.square.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items as listItems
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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.lelonio.square.data.HomeShelf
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.lelonio.square.ui.theme.SquareTheme
import dev.lelonio.square.ui.glass.GlassEffectConfig
import dev.lelonio.square.ui.glass.LiquidBottomTab
import dev.lelonio.square.ui.glass.LiquidBottomTabs
import dev.lelonio.square.ui.glass.liquidGlass
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.backdrop.backdrops.layerBackdrop
import dev.lelonio.square.ui.glass.backdrop.backdrops.rememberLayerBackdrop

/** What the window shows. Changed on the UI thread only. */
class AppState(private val scope: CoroutineScope) {
    var signedIn by mutableStateOf(false)
    var busy by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    var playlists by mutableStateOf(listOf<Playlist>())
    var shelves by mutableStateOf(listOf<HomeShelf>())
    var shown by mutableStateOf(listOf<Track>())
    var title by mutableStateOf("Choose a playlist, or search")
    private var shownContext = ""

    private val known = mutableMapOf<String, Track>()
    var current by mutableStateOf<Track?>(null)
    var playing by mutableStateOf(false)
    var positionMs by mutableStateOf(0L)
    var shuffle by mutableStateOf(false)
    var repeat by mutableStateOf(Repeat.OFF)
    var expanded by mutableStateOf(false)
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
        // Extra to the account's own lists: without it, Home still shows those.
        run(null, { Spotify.home() }) { found -> shelves = found }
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

    fun cycleRepeat() {
        repeat = Repeat.entries[(repeat.ordinal + 1) % Repeat.entries.size]
        val mode = repeat
        run(null, { NativeBridge.nativeSetRepeat(mode == Repeat.ALL, mode == Repeat.ONE) })
    }

    fun applyVolume() {
        val level = (volume * 65535).toInt()
        run(null, { NativeBridge.nativeSetVolume(level) })
    }

    fun signOut() = run("Signing out…", { Spotify.signOut() }) {
        signedIn = false
        playlists = emptyList()
        shelves = emptyList()
        shown = emptyList()
        current = null
        playing = false
        expanded = false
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
        onKeyEvent = {
            val close = it.key == Key.Escape && state.expanded
            if (close) state.expanded = false
            close
        },
        state = rememberWindowState(size = DpSize(1100.dp, 750.dp)),
    ) {
        SquareTheme(darkTheme = true) {
            Surface(Modifier.fillMaxSize(), color = Color(0xFF0D0E11), contentColor = Color(0xFFF7F8FA)) {
                App(state)
            }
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

/**
 * The page fills the window and the glass floats over it, as on the phone: the
 * page is recorded into [rememberLayerBackdrop] and the bars bend that picture.
 */
@Composable
private fun App(state: AppState) {
    val backdrop = rememberLayerBackdrop()
    var tab by remember { mutableStateOf(0) }
    var opened by remember { mutableStateOf<Playlist?>(null) }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().layerBackdrop(backdrop).background(Color(0xFF0D0E11))) {
            // The record's own colours behind the page.
            state.current?.artworkUrl?.let { Cover(it, Modifier.fillMaxSize().blur(90.dp).alpha(0.35f)) }
            when {
                !state.signedIn -> SignIn(state)
                tab == 2 -> SearchPage(state)
                opened != null -> TrackPage(state, onBack = { opened = null })
                tab == 0 -> HomeScreen(state, onOpen = { opened = it; state.open(it) })
                else -> LibraryPage(state, onOpen = { opened = it; state.open(it) })
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).widthIn(max = 720.dp).fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            state.busy?.let { Text(it) }
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.current != null) PlayerBar(state, backdrop)
            if (state.signedIn) {
                LiquidBottomTabs(
                    selectedTabIndex = { tab },
                    onTabSelected = { tab = it; opened = null },
                    backdrop = backdrop,
                    tabsCount = 3,
                    modifier = Modifier.width(390.dp),
                    accentColor = Color(0xFFF7F8FA),
                    indicatorColor = Color.Black.copy(alpha = 0.3f),
                ) {
                    LiquidBottomTab({ tab = 0; opened = null }) {
                        Icon(Icons.Default.Home, null)
                        Text("Home", fontSize = 11.sp)
                    }
                    LiquidBottomTab({ tab = 1; opened = null }) {
                        Icon(Icons.Default.LibraryMusic, null)
                        Text("Library", fontSize = 11.sp)
                    }
                    LiquidBottomTab({ tab = 2; opened = null }) {
                        Icon(Icons.Default.Search, null)
                        Text("Search", fontSize = 11.sp)
                    }
                }
            }
        }
        if (state.expanded) PlayerScreen(state, onClose = { state.expanded = false })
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

/** Room under the last row for the bars floating over the page. */
private val UnderBars = PaddingValues(bottom = 200.dp)

@Composable
private fun PageTitle(text: String) =
    Text(text, Modifier.padding(vertical = 20.dp), fontSize = 34.sp, fontWeight = FontWeight.Bold, maxLines = 1)

@Composable
private fun LibraryPage(state: AppState, onOpen: (Playlist) -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PageTitle("Library") }
            TextButton(onClick = state::signOut) { Text("Sign out") }
        }
        LazyVerticalGrid(
            GridCells.Adaptive(170.dp),
            contentPadding = UnderBars,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(state.playlists) { playlist ->
                Column(Modifier.clickable { onOpen(playlist) }) {
                    Cover(playlist.artworkUrl, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)))
                    Text(playlist.name, Modifier.padding(top = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun TrackPage(state: AppState, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back") }
            PageTitle(state.title)
        }
        TrackList(state)
    }
}

@Composable
private fun SearchPage(state: AppState) {
    var term by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        PageTitle("Search")
        OutlinedTextField(
            term,
            { term = it },
            Modifier.fillMaxWidth().padding(bottom = 12.dp).onKeyEvent {
                if (it.key == Key.Enter && it.type == KeyEventType.KeyUp) state.search(term)
                false
            },
            placeholder = { Text("Songs, then press Enter") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            singleLine = true,
            shape = RoundedCornerShape(50),
        )
        TrackList(state)
    }
}

@Composable
private fun TrackList(state: AppState) {
    LazyColumn(contentPadding = UnderBars) {
        itemsIndexed(state.shown) { index, track ->
            Row(
                Modifier.fillMaxWidth().clickable { state.play(index) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Cover(track.artworkUrl, Modifier.size(46.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        track.name,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (track.uri == state.current?.uri) MaterialTheme.colorScheme.primary
                        else Color.Unspecified,
                        fontWeight = if (track.uri == state.current?.uri) FontWeight.Bold else null,
                    )
                    Text(track.artist, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                }
                Text(time(track.durationMs), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun PlayerBar(state: AppState, backdrop: Backdrop) {
    val track = state.current ?: return
    var dragged by remember { mutableStateOf<Float?>(null) }
    val length = track.durationMs.coerceAtLeast(1)
    val at = dragged?.toLong() ?: state.positionMs.coerceAtMost(length)
    Column(
        Modifier.fillMaxWidth()
            .liquidGlass(GlassEffectConfig(), RoundedCornerShape(30.dp), ownBackdrop = backdrop)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Cover(
                track.artworkUrl,
                Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)).clickable { state.expanded = true },
            )
            Column(Modifier.weight(1f).clickable { state.expanded = true }.padding(horizontal = 12.dp)) {
                Text(track.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, maxLines = 1, style = MaterialTheme.typography.bodySmall)
            }
            IconButton(onClick = state::toggleShuffle) {
                Icon(Icons.Default.Shuffle, "Shuffle", Modifier.alpha(if (state.shuffle) 1f else 0.45f))
            }
            IconButton(onClick = state::previous) { Icon(Icons.Default.SkipPrevious, "Previous") }
            IconButton(onClick = state::toggle) {
                Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", Modifier.size(34.dp))
            }
            IconButton(onClick = state::next) { Icon(Icons.Default.SkipNext, "Next") }
            Icon(Icons.Default.VolumeUp, "Volume", Modifier.padding(start = 8.dp))
            Slider(
                value = state.volume,
                onValueChange = { state.volume = it },
                onValueChangeFinished = state::applyVolume,
                modifier = Modifier.width(90.dp).padding(start = 6.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(time(at), style = MaterialTheme.typography.bodySmall)
            Slider(
                value = at.toFloat(),
                onValueChange = { dragged = it },
                onValueChangeFinished = {
                    dragged?.let { state.seek(it.toLong()) }
                    dragged = null
                },
                valueRange = 0f..length.toFloat(),
                modifier = Modifier.weight(1f).height(28.dp).padding(horizontal = 10.dp),
            )
            Text(time(length), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private val covers = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

@Composable
internal fun Cover(url: String?, modifier: Modifier) {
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
    image?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) }
        ?: Box(modifier.background(Color.White.copy(alpha = 0.08f)))
}

internal fun time(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)
