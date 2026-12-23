package dev.lelonio.square.ui.home

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Bold
import com.adamglin.phosphoricons.Fill
import com.adamglin.phosphoricons.bold.X
import com.adamglin.phosphoricons.fill.Play
import dev.lelonio.square.R
import dev.lelonio.square.data.SpotifyWrapped
import dev.lelonio.square.ui.glass.pressable
import kotlinx.coroutines.launch

/** How long a story stays before the next one, unless held. */
private const val STORY_MS = 7_000

/** The page behind every story: Spotify's own near-black. */
private val STORY_GROUND = Color(0xFF121212)

/**
 * The year's Wrapped, a story at a time, over everything.
 *
 * Spotify's app plays each story as a Rive animation; Square draws what the
 * animation says. A tap on the right goes on, on the left goes back, and a
 * finger held down holds the story. The song Spotify plays under a story is a
 * pill at the foot of it, which plays the song here.
 */
@Composable
fun WrappedStories(
    stories: List<SpotifyWrapped.Story>,
    onPlay: (SpotifyWrapped.Song) -> Unit,
    onDismiss: () -> Unit,
) {
    if (stories.isEmpty()) return
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var index by remember { mutableIntStateOf(0) }
        var held by remember { mutableStateOf(false) }
        val progress = remember { Animatable(0f) }
        val story = stories[index]
        val accent = story.accent?.let { Color(it) } ?: Color(0xFFA1A2F7)
        val glow by animateColorAsState(accent, tween(600), label = "wrappedGlow")

        // The clock of the story on screen. Held, it stops where it is; let
        // go, it carries on from there.
        LaunchedEffect(index, held) {
            if (held) {
                progress.stop(); return@LaunchedEffect
            }
            val left = ((1f - progress.value) * STORY_MS).toInt().coerceAtLeast(1)
            progress.animateTo(1f, tween(left, easing = LinearEasing))
            if (index < stories.lastIndex) {
                progress.snapTo(0f); index++
            } else {
                onDismiss()
            }
        }
        suspend fun go(to: Int) {
            if (to < 0) {
                progress.snapTo(0f); return
            }
            if (to > stories.lastIndex) {
                onDismiss(); return
            }
            progress.snapTo(0f)
            index = to
        }

        Box(
            Modifier
                .fillMaxSize()
                .background(story.ground?.let { Color(it) } ?: STORY_GROUND)
                // The story's colour as light from below, as Spotify's own
                // stories are lit.
                .drawBehind {
                    drawRect(
                        Brush.radialGradient(
                            listOf(glow.copy(alpha = 0.45f), glow.copy(alpha = 0.10f), Color.Transparent),
                            center = Offset(size.width * 0.5f, size.height * 1.05f),
                            radius = size.height * 0.85f,
                        ),
                    )
                    drawRect(
                        Brush.radialGradient(
                            listOf(glow.copy(alpha = 0.18f), Color.Transparent),
                            center = Offset(size.width * 0.1f, 0f),
                            radius = size.width,
                        ),
                    )
                }
                .pointerInput(stories) {
                    detectTapGestures(
                        onPress = {
                            held = true
                            tryAwaitRelease()
                            held = false
                        },
                        onTap = { at ->
                            val forward = at.x > size.width / 3f
                            scope.launch { go(if (forward) index + 1 else index - 1) }
                        },
                    )
                },
        ) {
            // Spotify's background for the story, under everything else.
            story.background?.let { animation ->
                androidx.compose.runtime.key(story.id) {
                    WrappedBackground(animation, Modifier.fillMaxSize())
                }
                // A veil between the animation and the words, which in
                // Spotify's app are placed around its brightest parts.
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
            }
            // The story's own stretch of music, as Spotify plays it.
            StoryAudio(story.audio)
            // The next story's, fetched while this one is read.
            LaunchedEffect(index) {
                stories.getOrNull(index + 1)?.background?.let { RiveCache.get(it) }
            }
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                // One bar a story, filling as it plays.
                Row(
                    Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    stories.indices.forEach { n ->
                        val fill = when {
                            n < index -> 1f
                            n == index -> progress.value
                            else -> 0f
                        }
                        Box(
                            Modifier
                                .weight(1f)
                                .height(3.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.25f)),
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth(fill)
                                    .height(3.dp)
                                    .background(Color.White),
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Wrapped",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        PhosphorIcons.Bold.X,
                        contentDescription = stringResource(R.string.close),
                        tint = Color.White,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .pressable(onDismiss)
                            .padding(8.dp),
                    )
                }

                AnimatedContent(
                    targetState = index,
                    transitionSpec = {
                        (fadeIn(tween(320)) + slideInVertically(tween(420)) { it / 12 }) togetherWith
                            fadeOut(tween(180))
                    },
                    label = "wrappedStory",
                    modifier = Modifier.weight(1f),
                ) { shown ->
                    StoryPage(stories[shown], accent = stories[shown].accent?.let { Color(it) } ?: accent)
                }

                story.song?.let { song ->
                    SongPill(song, onPlay = { onPlay(song) })
                }
            }
        }
    }
}

@Composable
private fun StoryPage(story: SpotifyWrapped.Story, accent: Color) {
    Column(
        Modifier
            .fillMaxSize()
            .semantics { contentDescription = story.title }
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        for (block in story.blocks) {
            when (block) {
                is SpotifyWrapped.Block.Count -> CountUp(block.value, accent, Modifier.align(Alignment.CenterHorizontally))
                is SpotifyWrapped.Block.Line -> StoryLine(
                    block,
                    accent,
                    Modifier.align(if (block.centered) Alignment.CenterHorizontally else Alignment.Start),
                )
                is SpotifyWrapped.Block.Row -> StoryRow(block, accent)
                is SpotifyWrapped.Block.Covers -> StoryCovers(block.urls, Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}

/**
 * Spotify's type scale, from its 1 (largest) to its 9, a step smaller than
 * the numbers would suggest: set wide, a line takes half as much room again.
 */
private fun sizeOf(style: Int) = when (style) {
    1 -> 56.sp
    2 -> 46.sp
    3 -> 38.sp
    4 -> 28.sp
    5 -> 22.sp
    6 -> 19.sp
    7 -> 16.sp
    8 -> 15.sp
    else -> 13.sp
}

/**
 * The stories' type: Roboto Flex, an open variable font with the two axes
 * Spotify's own Wrapped type is set on, weight and width, so the numbers in
 * the feed (800 and 150 for a title) can be used as they come. Spotify's own
 * font is not Square's to ship.
 */
private val storyFonts = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, androidx.compose.ui.text.font.FontFamily>()

@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
internal fun wrappedFont(weight: Int, width: Int): androidx.compose.ui.text.font.FontFamily {
    val w = weight.coerceIn(100, 1000)
    val wd = width.coerceIn(25, 151)
    return storyFonts.getOrPut(w to wd) {
        androidx.compose.ui.text.font.FontFamily(
            androidx.compose.ui.text.font.Font(
                R.font.roboto_flex,
                weight = FontWeight(w),
                variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(
                    androidx.compose.ui.text.font.FontVariation.weight(w),
                    androidx.compose.ui.text.font.FontVariation.width(wd.toFloat()),
                ),
            ),
        )
    }
}

@Composable
private fun StoryLine(line: SpotifyWrapped.Block.Line, accent: Color, modifier: Modifier = Modifier) {
    val color = line.color?.let { Color(it) } ?: accent
    val size = sizeOf(line.style)
    val box = line.box
    Text(
        line.text,
        color = color,
        fontSize = size,
        lineHeight = size * 1.1f,
        fontFamily = wrappedFont(line.weight, line.width),
        fontWeight = FontWeight(line.weight.coerceIn(100, 1000)),
        textAlign = if (line.centered) TextAlign.Center else TextAlign.Start,
        // Shadowed where it stands straight on the animation; a pill is its
        // own ground.
        style = androidx.compose.material3.LocalTextStyle.current.copy(
            shadow = if (box == null) {
                androidx.compose.ui.graphics.Shadow(Color.Black.copy(alpha = 0.55f), blurRadius = 18f)
            } else {
                null
            },
        ),
        modifier = modifier.then(
            if (box != null) {
                Modifier
                    .clip(RoundedCornerShape(box.radius.dp))
                    .background(Color(box.color))
                    .padding(horizontal = box.horizontal.dp, vertical = box.vertical.dp)
            } else {
                Modifier
            },
        ),
    )
}

@Composable
private fun StoryRow(row: SpotifyWrapped.Block.Row, accent: Color) {
    val box = row.box
    Row(
        Modifier
            .fillMaxWidth()
            .then(
                if (box != null) {
                    Modifier
                        .clip(RoundedCornerShape(box.radius.dp))
                        .background(Color(box.color))
                        .padding(horizontal = box.horizontal.dp, vertical = (box.vertical + 4).dp)
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            row.rank,
            color = accent,
            fontSize = 22.sp,
            fontFamily = wrappedFont(400, 100),
            textAlign = TextAlign.Center,
            modifier = Modifier.width(32.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                row.name,
                color = accent,
                fontSize = 19.sp,
                lineHeight = 21.sp,
                fontFamily = wrappedFont(800, 150),
                fontWeight = FontWeight(800),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            row.detail?.let {
                Text(
                    it,
                    color = accent,
                    fontSize = 15.sp,
                    fontFamily = wrappedFont(400, 100),
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
private fun StoryCovers(urls: List<String>, modifier: Modifier = Modifier) {
    if (urls.size == 1) {
        AsyncImage(
            model = urls.first(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.size(220.dp).clip(RoundedCornerShape(12.dp)),
        )
        return
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        urls.take(4).forEach { url ->
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(8.dp)),
            )
        }
    }
}

/** The minutes, counted up from nothing as the story opens. */
@Composable
private fun CountUp(value: Long, accent: Color, modifier: Modifier = Modifier) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(value) {
        shown.animateTo(value.toFloat(), tween(1_800, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    Text(
        java.text.NumberFormat.getIntegerInstance().format(shown.value.toLong()),
        color = accent,
        fontSize = 72.sp,
        lineHeight = 76.sp,
        fontFamily = wrappedFont(800, 150),
        fontWeight = FontWeight(800),
        modifier = modifier,
    )
}

@Composable
private fun SongPill(song: SpotifyWrapped.Song, onPlay: () -> Unit) {
    AnimatedContent(targetState = song, label = "wrappedSong") { shown ->
        Row(
            Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.12f))
                .pressable(onPlay)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AsyncImage(
                model = shown.cover,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(40.dp).clip(CircleShape),
            )
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    shown.name,
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    shown.artist,
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                PhosphorIcons.Fill.Play,
                contentDescription = stringResource(R.string.play),
                tint = Color.White,
                modifier = Modifier.padding(end = 10.dp).size(20.dp),
            )
        }
    }
}

/**
 * Spotify's own background for a story, played under Square's words.
 *
 * The file and the pictures it names are fetched once and kept for the run of
 * the app; the next story's are fetched while this one plays (see
 * [prefetchBackground]). Until they are in, and if they never come, the page
 * is the plain ground with its light.
 */
@Composable
internal fun WrappedBackground(
    animation: SpotifyWrapped.Animation,
    modifier: Modifier = Modifier,
    /** Squeezed into a wide frame rather than cropped, for the home's banner. */
    squeeze: Boolean = false,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var loaded by remember(animation) { mutableStateOf<RiveBytes?>(null) }
    LaunchedEffect(animation) { loaded = RiveCache.get(animation) }
    val shown = remember(animation) { Animatable(0f) }
    LaunchedEffect(loaded) { if (loaded != null) shown.animateTo(1f, tween(500)) }
    val bytes = loaded ?: return
    androidx.compose.ui.viewinterop.AndroidView(
        factory = {
            runCatching { app.rive.runtime.kotlin.core.Rive.init(context.applicationContext) }
            app.rive.runtime.kotlin.RiveAnimationView(it, null)
        },
        update = { view ->
            if (view.tag === bytes) return@AndroidView
            view.tag = bytes
            runCatching {
                val loader = object : app.rive.runtime.kotlin.core.FileAssetLoader() {
                    override fun loadContents(
                        asset: app.rive.runtime.kotlin.core.FileAsset,
                        inBandBytes: ByteArray,
                    ): Boolean {
                        val image = bytes.images[asset.name] ?: return false
                        return asset.decode(image)
                    }
                }
                val file = app.rive.runtime.kotlin.core.File(
                    bytes.file,
                    app.rive.runtime.kotlin.core.Rive.defaultRendererType,
                    loader,
                )
                view.setRiveFile(
                    file,
                    // In the banner the light above and below keeps its
                    // shape, held to its own edge; the rest fills the frame.
                    fit = when {
                        !squeeze -> app.rive.runtime.kotlin.core.Fit.COVER
                        "-top-" in animation.url || "-bottom-" in animation.url ->
                            app.rive.runtime.kotlin.core.Fit.FIT_WIDTH
                        else -> app.rive.runtime.kotlin.core.Fit.FILL
                    },
                    alignment = when {
                        squeeze && "-top-" in animation.url -> app.rive.runtime.kotlin.core.Alignment.TOP_CENTER
                        squeeze && "-bottom-" in animation.url -> app.rive.runtime.kotlin.core.Alignment.BOTTOM_CENTER
                        else -> app.rive.runtime.kotlin.core.Alignment.CENTER
                    },
                    autoplay = true,
                )
            }.onFailure { android.util.Log.i("SpotifyWrapped", "background not played: ${it.message}") }
        },
        modifier = modifier.graphicsLayer { alpha = shown.value },
    )
}

/** Fetches an animation ahead of drawing it; false when it will not come. */
internal suspend fun wrappedLoaded(animation: SpotifyWrapped.Animation): Boolean = RiveCache.get(animation) != null

private class RiveBytes(val file: ByteArray, val images: Map<String, ByteArray>)

/** The backgrounds already fetched, by their file's address. */
private object RiveCache {
    private val kept = java.util.concurrent.ConcurrentHashMap<String, RiveBytes>()
    private val lock = kotlinx.coroutines.sync.Mutex()

    suspend fun get(animation: SpotifyWrapped.Animation): RiveBytes? {
        kept[animation.url]?.let { return it }
        return lock.withLockSafe {
            kept[animation.url] ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val file = download(animation.url)
                    val images = animation.images.mapValues { (_, url) -> download(url) }
                    RiveBytes(file, images)
                }.getOrNull()
            }?.also { kept[animation.url] = it }
        }
    }

    private suspend fun <T> kotlinx.coroutines.sync.Mutex.withLockSafe(block: suspend () -> T): T {
        lock()
        try {
            return block()
        } finally {
            unlock()
        }
    }

    private fun download(url: String): ByteArray {
        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        return connection.inputStream.use { it.readBytes() }
    }
}

/** The volume Spotify plays a story's music at. */
private const val STORY_VOLUME = 0.5f

/**
 * Plays [url] while the stories are open: the stretch of a song Spotify chose
 * for the story on screen. The same stretch carries on across the stories
 * that share it rather than starting again; a new one fades the old out.
 *
 * Square's own music steps aside for it, as for a call: the stories hold the
 * audio focus for as long as they are open, and give it back on closing,
 * which lets the music go on where it was.
 */
@Composable
private fun StoryAudio(url: String?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sound = remember { StorySound(context) }
    // Only while the app is in front: left behind, it played on in a loop.
    androidx.lifecycle.compose.LifecycleStartEffect(sound) {
        sound.resume()
        onStopOrDispose { sound.pause() }
    }
    androidx.compose.runtime.DisposableEffect(sound) {
        onDispose { sound.release() }
    }
    LaunchedEffect(url) {
        sound.fadeOut()
        if (url != null) sound.play(url)
    }
}

/** What [StoryAudio] plays with, and the audio focus it plays under. */
private class StorySound(context: android.content.Context) {
    private val audio = context.getSystemService(android.media.AudioManager::class.java)
    private val attributes = android.media.AudioAttributes.Builder()
        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focus =
        android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(::onFocus)
            .build()

    private var player: android.media.MediaPlayer? = null

    /** Whether [player] has got far enough to be started. */
    private var ready = false

    /** Whether it may be heard: in front, and with the focus. */
    private var allowed = false

    /** Somebody else is playing for good, a song started from the story itself among them. */
    private var lost = false

    private fun onFocus(change: Int) {
        when (change) {
            android.media.AudioManager.AUDIOFOCUS_GAIN -> allow(true)
            android.media.AudioManager.AUDIOFOCUS_LOSS -> {
                lost = true
                allow(false)
            }
            else -> allow(false)
        }
    }

    private fun allow(yes: Boolean) {
        allowed = yes
        val current = player?.takeIf { ready } ?: return
        runCatching { if (yes) current.start() else current.pause() }
    }

    fun resume() {
        if (lost) return
        audio?.requestAudioFocus(focus)
        allow(true)
    }

    fun pause() {
        allow(false)
        audio?.abandonAudioFocusRequest(focus)
    }

    /** Out over a third of a second, rather than cut. */
    suspend fun fadeOut() {
        val old = player ?: return
        try {
            for (step in 9 downTo 0) {
                runCatching { old.setVolume(STORY_VOLUME * step / 10f, STORY_VOLUME * step / 10f) }
                kotlinx.coroutines.delay(35)
            }
        } finally {
            if (player === old) release()
        }
    }

    fun play(url: String) {
        val next = android.media.MediaPlayer()
        player = next
        ready = false
        runCatching {
            next.setAudioAttributes(attributes)
            next.setDataSource(url)
            next.isLooping = true
            next.setVolume(STORY_VOLUME, STORY_VOLUME)
            next.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                ready = true
                if (allowed) it.start()
            }
            next.prepareAsync()
        }.onFailure { android.util.Log.i("SpotifyWrapped", "story audio not played: ${it.message}") }
    }

    fun release() {
        player?.release()
        player = null
        ready = false
    }
}
