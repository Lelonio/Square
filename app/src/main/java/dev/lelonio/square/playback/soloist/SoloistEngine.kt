package dev.lelonio.square.playback.soloist

import android.content.Context
import android.util.Log
import dev.lelonio.square.playback.StreamQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Spotify Soloist, Spotify's own headless player, run inside this app.
 *
 * Soloist is a glibc program; it runs on a glibc of our own (Debian's, with
 * the few system calls Android's app sandbox refuses answered the way glibc
 * already handles), its audio comes through our libpulse.so.0 into
 * [SoloistAudio] and Square's own output, and it is driven two ways:
 *
 *  - its local WebSocket, for everything it says about itself (what is
 *    playing, where, paused or not) and for the transport (pause, resume,
 *    seek, skip, shuffle, repeat);
 *  - Spotify Connect, through the Spotify engine's session, for starting a
 *    queue: the WebSocket's `play` takes one URI, and a queue is a list, a
 *    place in it and a time.
 *
 * Soloist logs in once, by being picked in a Spotify app (Connect pairing);
 * after that it restores the session by itself on every start.
 */
object SoloistEngine {
    private const val TAG = "Soloist"

    /** Spotify's name for smart shuffle, in the options' modes. */
    private const val SMART_SHUFFLE_MODE = "RECOMMENDATION"

    /** How long a run started for refused plays is given to sign in before another; see [play]. */
    private const val RESTART_PATIENCE_MS = 30_000L

    /** How long a new run is given for Spotify to know its device; see [play]. */
    private const val REGISTER_GRACE_MS = 30_000L

    /**
     * The position Soloist reported, and the moment it was true. A [speed] of
     * nothing is a place held still (paused): [now] stays on it.
     */
    data class Anchor(val positionMs: Long, val atMs: Long, val speed: Double) {
        /**
         * The music gone out when this was taken (later, for a song still
         * behind the one heard); not part of what makes two the same.
         *
         * Soloist's moment is read on this phone's clock, as its own is, but
         * kept to the last few seconds: a moment ahead of the clock (a clock
         * set meanwhile) or older than what the history holds read the music
         * at the wrong place, and the time jumped by as much.
         */
        @Volatile
        var audioAtMs: Double = SoloistAudio.playedAt(
            atMs.coerceIn(System.currentTimeMillis() - ANCHOR_PAST_MS, System.currentTimeMillis()),
        )

        /**
         * Where the song is now: as far on from [positionMs] as the music that
         * has gone out since. Not the clock times a speed: the tempo the
         * listener sets is done on the way out of Soloist, and the music moves
         * at what the stretcher makes of it, which is close to the slider and
         * not quite it. Reckoned by the clock, the lyrics drifted from the
         * song between two reports of Soloist's, more the longer it played.
         * Paused (or waiting for data) the music stops, and so does this.
         */
        fun now(): Long {
            if (speed == 0.0) return positionMs
            val gone = SoloistAudio.audiblePlayedMs() - audioAtMs
            return positionMs + gone.coerceAtLeast(0.0).toLong()
        }

        /** Held where the music is now: a pause, the music clock kept to go on from. */
        internal fun held(): Anchor =
            if (speed == 0.0) this
            else Anchor(now(), System.currentTimeMillis(), 0.0).also { it.audioAtMs = SoloistAudio.audiblePlayedMs() }

        /**
         * Let go on from where it was held, on the music gone out since it was:
         * whatever the track took in while paused is heard first after it, and
         * counted.
         */
        internal fun running(): Anchor =
            if (speed != 0.0) this
            else Anchor(positionMs, System.currentTimeMillis(), 1.0).also { it.audioAtMs = audioAtMs }
    }

    /** How far back a moment of Soloist's is read on the music; see [Anchor.audioAtMs]. */
    private const val ANCHOR_PAST_MS = 8_000L

    /**
     * Below this, a new song's place as Soloist first gives it is its start:
     * Soloist counts the old song's dissolve played meanwhile as the new one's.
     */
    private const val SONG_START_MS = 2_000L

    /** How long after its start a dissolve's 'N' may still say where a song began. */
    private const val DISSOLVE_WINDOW_MS = 15_000L

    /** How long a song keeps looking for where it began; see [audioBegan]. */
    private const val SONG_WINDOW_MS = 30_000L

    /** A play's song found by its uri alone, not its place; see playContext. */
    private const val BY_URI = -2

    /** A song as Soloist describes it, with what the player shows of it. */
    data class Song(
        val uri: String,
        val name: String = "",
        val artists: List<Pair<String, String?>> = emptyList(),
        val album: String = "",
        val albumUri: String? = null,
        val coverUrl: String? = null,
        val durationMs: Long = 0,
        val explicit: Boolean = false,
    )

    /** One place in Soloist's queue: [source] is context, queue or autoplay. */
    data class QueueEntry(val uid: String, val source: String, val song: Song)

    data class State(
        val running: Boolean = false,
        val loggedIn: Boolean = false,
        val active: Boolean = false,
        /** idle, playing, paused or buffering, as Soloist says it. */
        val status: String = "idle",
        val uri: String? = null,
        /** What Soloist plays the song from: a playlist, an album, or our own list. */
        val contextUri: String? = null,
        val durationMs: Long = 0,
        val anchor: Anchor? = null,
        val shuffle: Boolean = false,
        /** Smart shuffle: Spotify's recommendations mixed into the shuffled context. */
        val smartShuffle: Boolean = false,
        val repeat: String = "off",
        /** Bumped on every track_changed, so the same URI twice is still news. */
        val trackSerial: Int = 0,
        /** The song playing, described. */
        val song: Song? = null,
        /** Soloist's queue: what played, newest first, and what comes, next first. */
        val previous: List<QueueEntry> = emptyList(),
        val upcoming: List<QueueEntry> = emptyList(),
        /** The song [anchor] is a place in; a song's first word is taken whatever came before it. */
        val anchorUri: String? = null,
        /**
         * Whether the music of the song named is going out: false from a
         * change of song until its first sound, while the old song's tail, a
         * load or a silence is what is heard. Its time does not run meanwhile.
         */
        val heard: Boolean = true,
        /** When Soloist last named a song other than the one before (wall clock). */
        val songAt: Long = 0,
        /** When music last began after a gap (a skip, a load, a pause), wall clock; see [audioBegan]. */
        val beganAt: Long = 0,
        /** Bumped when where the song began is learned, and its time worked out from there anew. */
        val beganSerial: Int = 0,
    ) {
        /** Playing, or meaning to: playing, or waiting for data to play. */
        val playing get() = status == "playing" || status == "buffering"

        /** Waiting for data: a song loading, or the network behind. */
        val isBuffering get() = status == "buffering"

        /** Playing as Soloist says it, not waiting for anything. */
        val isActuallyPlaying get() = status == "playing"
    }

    /** Whether a status of Soloist's runs the time (on the music clock) or holds it. */
    private fun runs(status: String) = status == "playing" || status == "buffering"

    // ------------------------------------------------------ where songs begin

    private val songLock = Any()

    /** Where the music of the song playing began, by [SoloistAudio.playedMs], once known. */
    private var songMark: Double? = null
    private var songMarkAt = 0L
    private var songMarkDissolved = false

    /** Whether the song playing has been placed for good: no later sound is its beginning. */
    private var songSettled = true

    /** Until when Soloist's word on the song is put on [songMark]; see [fit]. */
    private var songFitUntil = 0L

    /** When the song playing was named (wall clock). */
    private var songSince = 0L

    /**
     * Where the song playing was started from, when that is known: the place
     * a play sent it to, or its beginning when the one before it ran into it
     * here. Null for a song whose start Square did not see (taken over from
     * another device), whose place only Soloist can say.
     */
    private var songStartMs: Long? = null

    /** The place the last play sent its song to, until that song is named. */
    @Volatile
    private var playStart: Pair<String, Long>? = null

    /** A new song named: where it begins is looked for from its next sound. */
    private fun songChanged(now: Long, uri: String?) = synchronized(songLock) {
        val sent = playStart
        val before = _state.value
        songStartMs = when {
            sent != null && sent.first == uri -> sent.second
            // Run into from the song before, heard here: from its beginning.
            sent == null && before.heard && before.playing -> 0L
            else -> null
        }
        if (sent?.first == uri) playStart = null
        songMark = null
        songMarkAt = 0L
        songMarkDissolved = false
        songSettled = false
        songFitUntil = 0L
        songSince = now
    }

    /** The song placed for good, by a seek or a pause: its next sound after a gap is no beginning. */
    private fun songPlaced() = synchronized(songLock) {
        songSettled = true
        songFitUntil = 0L
    }

    /**
     * [anchor], a place in a song still being placed, put on the music where
     * the song began: Soloist reckons its place from when it started the song,
     * and the old song's tail, a dissolve, or the music thrown away while it
     * loaded all went out after that, and were counted as the new song's.
     */
    private fun fit(anchor: Anchor?): Anchor? {
        anchor ?: return null
        val (mark, start) = synchronized(songLock) {
            (songMark.takeIf { System.currentTimeMillis() < songFitUntil } ?: return anchor) to songStartMs
        }
        if (anchor.speed == 0.0) return anchor
        anchor.audioAtMs = when {
            // Started from a place Square knows: the song is that place plus
            // the music heard since its first sound, whatever Soloist's clock
            // says. A song slow to start (a stream still loading) had Soloist
            // count the wait as music, and the lyrics ran that far ahead of
            // the singing for the whole song.
            start != null && anchor.positionMs >= start -> mark + (anchor.positionMs - start)
            anchor.positionMs < SONG_START_MS -> mark + anchor.positionMs
            else -> maxOf(anchor.audioAtMs, mark)
        }
        return anchor
    }

    /**
     * Soloist's music began after a gap, at [playedMs] of the music clock
     * ([dissolved]: libpulse's 'N', the first of a song a dissolve led into).
     * Called by [SoloistAudio] as it happens. The first such sound of a song
     * just named is where it begins; a dissolve's 'N' corrects a sound that
     * was still the old song's tail.
     */
    internal fun audioBegan(playedMs: Double, dissolved: Boolean) {
        val now = System.currentTimeMillis()
        val placed = synchronized(songLock) {
            val take = when {
                songSettled -> false
                songMark == null -> now - songSince < SONG_WINDOW_MS || !_state.value.heard
                else -> dissolved && !songMarkDissolved && now - songMarkAt < DISSOLVE_WINDOW_MS
            }
            if (take) {
                songMark = playedMs
                songMarkAt = now
                songMarkDissolved = dissolved
                songFitUntil = now + DISSOLVE_WINDOW_MS
                if (dissolved) songSettled = true
            }
            take
        }
        _state.update {
            if (!placed) return@update it.copy(beganAt = now)
            // The song's own anchor, or the one it was given as it was named.
            fit(it.anchor?.takeIf { _ -> it.anchorUri == null || it.anchorUri == it.uri })
            it.copy(heard = true, beganAt = now, beganSerial = it.beganSerial + 1)
        }
    }

    /** The dissolve libpulse makes of a change of song now: the skip's flag, else what it was started with. */
    internal fun dissolveMs(): Long {
        if (!::app.isInitialized) return confDissolveMs
        val flagged = runCatching { skipFlag(app).takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull() }.getOrNull()
        return flagged?.takeIf { it > 0 } ?: confDissolveMs
    }

    /** Whether Square has said the change of song coming is a skip, to be dissolved. */
    internal fun skipFlagUp(): Boolean = ::app.isInitialized && runCatching { skipFlag(app).exists() }.getOrDefault(false)

    /** The dissolve libpulse makes when no skip says otherwise; see [writeDissolves]. */
    @Volatile
    private var confDissolveMs = 0L

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Soloist's Connect device id, once it has said it. */
    @Volatile
    var deviceId: String? = null
        private set

    private lateinit var app: Context
    private val client = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var socket: WebSocket? = null

    private var codec: String? = null
    private var bitrate: Int? = null

    // ------------------------------------------------------------- settings

    /** The quality of what Soloist streams, said again after a song from its file. */
    fun sayQuality() = StreamQuality.stream(codec, bitrate)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("soloist", Context.MODE_PRIVATE)

    /**
     * Whether Soloist plays: chosen by the listener, and with all it needs (a
     * key, the binary, an account it signed in to). Chosen and not yet signed
     * in, librespot plays and Soloist waits on the network for the sign-in.
     */
    fun isEnabled(context: Context): Boolean = isWanted(context) && isReady(context) && _failed.value == null

    /**
     * Why Soloist was given up on for now, librespot playing meanwhile: it
     * would not stay up, or its build ran out. Cleared by anything that may
     * have mended it (a key, a new build, the choice made again, a new run of
     * the app).
     */
    private val _failed = MutableStateFlow<String?>(null)
    val failed: StateFlow<String?> = _failed.asStateFlow()

    /** Exits in a row, each soon after it started. */
    @Volatile
    private var crashes = 0

    private fun giveUp(reason: String?) {
        Log.w(TAG, "giving up on Soloist for now: $reason")
        _failed.value = reason ?: "Soloist stopped"
        refresh(app)
        // A build past its date is the likeliest cause, and the cure.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            SoloistDownload.fetch(app, force = true)
        }
    }

    /** Something changed that may let Soloist run again. */
    fun retry(context: Context) {
        crashes = 0
        if (_failed.value == null) return
        _failed.value = null
        refresh(context)
    }

    /** The listener's choice, kept from the moment it is made, the setup half done or not. */
    fun isWanted(context: Context): Boolean = prefs(context).getBoolean("enabled", false)

    /** A key and the binary: all Soloist needs to start. */
    fun canStart(context: Context): Boolean =
        SoloistRuntime.isInstalled(context) && SoloistRuntime.key(context).isNotEmpty()

    /** Able to start, and signed in once: Soloist keeps its credentials. */
    fun isReady(context: Context): Boolean = canStart(context) && signedInAccount(context) != null

    /** The account Soloist last signed in to, remembered across its restarts. */
    fun signedInAccount(context: Context): String? = prefs(context).getString("account", null)

    private val _enabled = MutableStateFlow<Boolean?>(null)
    private val _wanted = MutableStateFlow<Boolean?>(null)

    /** [isEnabled] as it changes, for the playback service to swap players on. */
    fun enabled(context: Context): StateFlow<Boolean?> {
        if (_enabled.value == null) refresh(context)
        return _enabled.asStateFlow()
    }

    /** [isWanted] as it changes, for the setup to show. */
    fun wanted(context: Context): StateFlow<Boolean?> {
        if (_wanted.value == null) refresh(context)
        return _wanted.asStateFlow()
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        if (enabled) retry(context)
        val playing = _enabled.value == true
        prefs(context).edit().putBoolean("enabled", enabled).apply()
        refresh(context)
        // Let go of while it was only waiting for its sign-in: nothing plays
        // through it, so it simply stops. (Playing, the service stops it once
        // librespot has taken the queue back.)
        if (!enabled && !playing) stop()
    }

    /** Re-reads what Soloist has, after a key, a download or a sign-in. */
    fun refresh(context: Context) {
        _wanted.value = isWanted(context)
        _enabled.value = isEnabled(context)
    }

    /** What the setup shows: the account Soloist is in, its build's days left, what went wrong. */
    data class Setup(
        val account: String? = null,
        val expiresInDays: Int? = null,
        val error: String? = null,
        val launchFailed: Boolean = false,
    )

    private val _setup = MutableStateFlow(Setup())

    /** The account remembered from an earlier run, until Soloist says it again. */
    fun rememberedSetup(context: Context): Setup =
        _setup.value.let { if (it.account == null) it.copy(account = signedInAccount(context)) else it }
    val setup: StateFlow<Setup> = _setup.asStateFlow()

    /**
     * The stream quality, as Soloist's prefs number it: 5 is lossless, 4 very
     * high, 3 high, 2 normal. Soloist takes it from Spotify's playback settings
     * for its device (see PlaybackSettings), which Square keeps to this.
     */
    fun quality(context: Context): Int = prefs(context).getInt("quality", 5)

    // ------------------------------------------------------------- lifecycle

    /** Between a start and its process being there: a second start meanwhile ran a second Soloist. */
    @Volatile
    private var launching = false

    @Synchronized
    fun start(context: Context) {
        app = context.applicationContext
        dev.lelonio.square.playback.HiFi.init(app)
        if (process?.isAlive == true || launching) return
        launching = true
        _setup.update { it.copy(launchFailed = false) }
        thread(name = "soloist-launch") {
            try {
                launch()
            } catch (t: Throwable) {
                Log.e(TAG, "start failed", t)
                _setup.update { it.copy(launchFailed = true) }
            } finally {
                launching = false
            }
        }
    }

    @Synchronized
    fun stop() {
        socket?.close(1000, null)
        socket = null
        process?.let { running ->
            running.destroy()
            runCatching { running.waitFor(3, TimeUnit.SECONDS) }
            if (running.isAlive) running.destroyForcibly()
            runCatching { running.waitFor(2, TimeUnit.SECONDS) }
        }
        process = null
        // And any other: one the app lost track of holds Soloist's data
        // directory, and every new run stops at once on "another session is
        // running" until the app itself is killed.
        killStrays()
        _state.value = State()
        StreamQuality.clear()
        if (::app.isInitialized) ZeroConf.withdraw(app)
    }

    /**
     * Stops Soloist and starts it again, for what it reads only on start (the
     * stream quality). The session is restored by Soloist itself; what was
     * playing is put back by whoever drives it, which [restarted] tells.
     */
    fun restart(context: Context) {
        stop()
        start(context)
    }

    /** Bumped when a restart has brought Soloist back logged in. */
    private val _restarted = MutableStateFlow(0)
    val restarted: StateFlow<Int> = _restarted.asStateFlow()
    @Volatile private var restarting = false

    /** When a refused play last started Soloist again; see [play]. */
    @Volatile private var restartedForPlayAt = 0L

    /** When the running Soloist was started; see [play]. */
    @Volatile private var runStartedAt = 0L

    /** Counts the plays sent, so an older one still asking gives way; see [play]. */
    private val playGeneration = java.util.concurrent.atomic.AtomicInteger()

    /** Whether the running Soloist was started normalising; see [setNormalisation]. */
    @Volatile private var normalisedWith: Boolean? = null

    private fun normalisationDb(app: Context): Int =
        (app.applicationContext as? dev.lelonio.square.SquareApplication)?.preferences?.normalisationDb?.value
            ?: dev.lelonio.square.data.Normalisation.DEFAULT_DB

    private fun gainFor(db: Int): Float =
        if (db == dev.lelonio.square.data.Normalisation.OFF) 0f else db.toFloat()

    /**
     * The listener's normalisation amount: the gain over Soloist's own
     * normalisation at once, and normalisation itself on or off with a new
     * run, as Soloist reads it only on start (the song carries on).
     */
    fun setNormalisation(context: Context, db: Int) {
        SoloistAudio.output.setFloatGainDb(gainFor(db))
        val on = db != dev.lelonio.square.data.Normalisation.OFF
        if (normalisedWith != null && normalisedWith != on) reconfigure(context)
    }

    /** Settings Soloist reads only on start (the crossfade): restarted, the song carries on. */
    fun reconfigure(context: Context) {
        if (process?.isAlive != true) return
        restarting = true
        restart(context)
    }

    private fun dissolvesFile(context: Context) = File(SoloistRuntime.home(context), "xfade")

    /**
     * How far libpulse keeps the music ahead, and the dissolve into a song
     * Square starts itself: written where libpulse reads them each second, so
     * a change of the crossfade or of the skip fade needs no new run of
     * Soloist (which stopped the music, and was taken for a crash).
     */
    fun writeDissolves(context: Context) {
        val crossfade = dev.lelonio.square.data.CrossfadeStore(context).durationMs()
        val skipFade = (context.applicationContext as? dev.lelonio.square.SquareApplication)?.preferences?.skipFadeMs() ?: 0
        val dissolve = if (skipFade > 0) skipFade else crossfade.coerceAtMost(1500)
        confDissolveMs = dissolve.toLong()
        runCatching { dissolvesFile(context).writeText("${aheadMs(context) - 500} $dissolve\n") }
    }

    /** What libpulse keeps ahead of what is heard, as it works it out from [writeDissolves]. */
    fun aheadMs(context: Context): Long {
        val crossfade = dev.lelonio.square.data.CrossfadeStore(context).durationMs()
        val skipFade = (context.applicationContext as? dev.lelonio.square.SquareApplication)?.preferences?.skipFadeMs() ?: 0
        return maxOf(skipFade, crossfade).coerceAtMost(12_000).toLong().coerceAtLeast(1_000) + 500
    }

    /**
     * The quality chosen in Square, written where Soloist reads it: told at
     * once, it takes it from its next song. Not yet running, it is written
     * once Soloist has said which device it is; see [syncQuality].
     */
    fun setQuality(context: Context, level: Int) {
        prefs(context).edit().putInt("quality", level).apply()
        val device = deviceId ?: return
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            PlaybackSettings.setQuality(device, level)
        }
    }

    /**
     * Spotify's playback settings for [device] brought to the quality chosen
     * in Square. A device just started is not known to them for a few
     * seconds, and asked about then is "not found": asked again until it is.
     *
     * Written even when they already say it: a Soloist just started plays
     * lossless whatever its settings say, until a change of them reaches it.
     */
    private fun syncQuality(device: String) {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            repeat(6) { attempt ->
                kotlinx.coroutines.delay(if (attempt == 0) 3_000L else 10_000L)
                if (deviceId != device) return@launch
                val now = PlaybackSettings.quality(device)
                val wanted = quality(app)
                Log.i(TAG, "quality at start: settings say $now, chosen $wanted")
                if (now == null) return@repeat
                if (PlaybackSettings.setQuality(device, wanted)) return@launch
            }
        }
    }

    /**
     * Kills every Soloist of this app's that is still alive, found by its
     * command line: the app's own processes are the only ones it can see.
     */
    private fun killStrays() {
        val data = "/soloist/data"
        val found = File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty().mapNotNull { dir ->
            val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
            if (pid == android.os.Process.myPid()) return@mapNotNull null
            val cmdline = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@mapNotNull null
            val args = String(cmdline).split('\u0000')
            pid.takeIf { args.firstOrNull()?.endsWith("libsqld.so") == true && args.any { data in it } }
        }
        if (found.isEmpty()) return
        found.forEach {
            Log.w(TAG, "killing a Soloist left running (pid $it)")
            android.os.Process.sendSignal(it, android.os.Process.SIGNAL_KILL)
        }
        val until = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < until && found.any { File("/proc/$it").exists() }) Thread.sleep(50)
    }

    /**
     * How many megabytes Soloist may keep of what it plays. Lossless songs are
     * 25 to 35 MB each, and the 300 that this was held only the last ten or
     * so: a song heard a moment ago was fetched again. A tenth of the space
     * the phone has free, between those 300 and 2 GB.
     */
    private fun cacheSizeMb(dir: File): Long {
        val free = runCatching { android.os.StatFs(dir.path).availableBytes / (1024 * 1024) }.getOrDefault(0L)
        return (free / 10).coerceIn(300L, 2048L)
    }

    private fun launch() {
        killStrays()
        val dir = SoloistRuntime.install(app)
        if (!SoloistRuntime.binary(app).exists()) {
            Log.w(TAG, "Soloist not downloaded")
            return
        }
        // A newer build, when Spotify has one: Soloist builds stop working
        // about ninety days after release. Taken at the next start.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            SoloistDownload.fetch(app)
        }
        SoloistRuntime.writeResolver(app, dir)
        val crossfadeMs = dev.lelonio.square.data.CrossfadeStore(app).durationMs()
        val normalisationDb = normalisationDb(app)
        SoloistRuntime.writeQuality(dir, quality(app), normalisationDb != dev.lelonio.square.data.Normalisation.OFF)
        normalisedWith = normalisationDb != dev.lelonio.square.data.Normalisation.OFF
        SoloistAudio.output.setFloatGainDb(gainFor(normalisationDb))
        val fifo = File(app.cacheDir, "soloist-pcm")
        SoloistAudio.open(fifo)

        val key = SoloistRuntime.key(app)
        if (key.isEmpty()) {
            Log.w(TAG, "no Soloist key")
            return
        }
        val builder = ProcessBuilder(
            SoloistRuntime.command(app, dir) + listOf(
                "-n", dev.lelonio.square.playback.ConnectName.forSoloist(app),
                "-D", File(dir, "data").path,
                "-C", File(dir, "cache").path,
                "-z", cacheSizeMb(dir).toString(),
                "-i", "100",
                "-w", "127.0.0.1:0",
                "-v",
                "-k", key,
            ),
        ).directory(dir).redirectErrorStream(true)
        SoloistRuntime.environment(app, dir, builder.environment())
        builder.environment()["SQUARE_PCM_FIFO"] = fifo.path
        // The listener's skip fade, done by our libpulse as a real dissolve:
        // the song being left keeps playing under the new one.
        // And the dissolve into a song Square starts itself (a song queued by
        // hand): the skip fade when it is on, else the crossfade, as far as
        // what is kept ahead of the old song allows.
        val skipFade = (app as? dev.lelonio.square.SquareApplication)?.preferences?.skipFadeMs() ?: 0
        val dissolve = if (skipFade > 0) skipFade else crossfadeMs.coerceAtMost(1500)
        builder.environment()["SQUARE_XFADE_MS"] = dissolve.toString()
        confDissolveMs = dissolve.toLong()
        // Soloist has no crossfade of its own to turn on (its setting lives in
        // the account's device settings now): Square makes every transition
        // itself, and libpulse keeps this much of the old song ahead for it.
        builder.environment()["SQUARE_XFADE_MAX_MS"] = maxOf(skipFade, crossfadeMs).coerceAtMost(12_000).toString()
        builder.environment()["SQUARE_XFADE_FLAG"] = skipFlag(app).path
        // The same two, read again while Soloist runs: see writeDissolves.
        writeDissolves(app)
        builder.environment()["SQUARE_XFADE_CONF"] = dissolvesFile(app).path

        val started = builder.start()
        val startedAt = System.currentTimeMillis()
        runStartedAt = startedAt
        process = started
        launching = false
        _state.update { it.copy(running = true) }
        Log.i(TAG, "started")
        val recent = ArrayDeque<String>()
        runCatching {
            started.inputStream.bufferedReader().forEachLine { line ->
                recent.addLast(line)
                if (recent.size > 30) recent.removeFirst()
                readLog(line)
            }
        }
        val code = runCatching { started.waitFor() }.getOrNull()
        Log.i(TAG, "exited $code")
        // What it said last, when it did not mean to stop.
        val unasked = process === started
        var said: String? = null
        if (code != 0 && unasked) {
            recent.forEach { Log.w(TAG, "| $it") }
            said = (recent.lastOrNull { " E [" in it || "rror" in it } ?: recent.lastOrNull())
                ?.replace(colour, "")?.substringAfter("] ")?.trim()
            _setup.update { it.copy(error = said) }
        }
        ZeroConf.withdraw(app)
        if (unasked) {
            process = null
            _state.value = State()
            StreamQuality.clear()
        }
        // Not asked to stop: up again, once, unless it keeps falling over
        // soon after starting or its build has run out; then librespot plays
        // until something changes.
        if (unasked && isWanted(app)) {
            // Not its fault with no network, where it cannot sign in and
            // stops: counted, it was given up on for as long as the app ran,
            // the network back or not. Up again with the network.
            if (awaitNetwork()) {
                if (process == null && isWanted(app)) start(app)
                return
            }
            val soon = System.currentTimeMillis() - startedAt < 30_000
            crashes = if (soon) crashes + 1 else 1
            val expired = (_setup.value.expiresInDays ?: 1) <= 0
            if (expired || crashes >= 2) {
                giveUp(said)
            } else {
                Thread.sleep(2000)
                start(app)
            }
        }
    }

    private val zeroconfLine = Regex("""ZeroConf service on port (\d+) path (\S+)""")
    private val expiresLine = Regex("""client expires in (-?\d+) days""")
    private val accountLine = Regex("""logged in as (\S+)""")
    private val deviceLine = Regex("""device_id=([0-9a-f-]{8,})""")
    private val socketLine = Regex("""websocket server listening on 127\.0\.0\.1:(\d+)""")
    private val codecLine = Regex("""\bcodec: (\w+)""")
    private val bitrateLine = Regex("""FileStreamer file average bitrate: (\d+)""")

    /** What Soloist says about itself that its WebSocket does not. */
    private val colour = Regex("\u001B\\[[0-9;]*m")

    private val _automixing = MutableStateFlow(false)

    /**
     * Whether Soloist is playing a mixed playlist as Spotify mixes it (it
     * says so as it works the transitions out): the player wears the mix's
     * button meanwhile. Reset with each play sent.
     */
    val automixing: StateFlow<Boolean> = _automixing.asStateFlow()

    /** Whether Soloist makes its own crossfade between songs; see readLog. */
    @Volatile
    var ownCrossfade = false
        private set

    /** Every line Soloist writes to the log, not only the useful ones: for a probe. */
    private const val VERBOSE_SOLOIST = false

    /** When Soloist was last started again for a sign-in the network failed. */
    @Volatile
    private var offlineRestartAt = 0L

    /** A restart for a failed sign-in already waiting; see [afterFailedSignIn]. */
    @Volatile
    private var retryPending = false

    /** How long after a sign-in the network failed Soloist is started again. */
    private const val OFFLINE_RETRY_MS = 10_000L

    /**
     * Soloist started while the phone kept the app off the network (asleep,
     * just installed) never signs in afterwards: its resolver stays without an
     * answer ("CURL error: 6") and it does not try again by itself. Started
     * again a little later, with the network's servers read anew.
     */
    private fun afterFailedSignIn() {
        if (_state.value.loggedIn || retryPending) return
        val now = System.currentTimeMillis()
        // A second failure within the minute (the network still gone when
        // the first retry ran) is tried again once the minute is up, not
        // dropped: dropped, Soloist stayed signed out for good, and with it
        // the phone was missing from every device list.
        val wait = maxOf(OFFLINE_RETRY_MS, offlineRestartAt + 60_000 - now)
        retryPending = true
        Log.w(TAG, "sign-in failed on the network: starting Soloist again in ${wait / 1000} s")
        thread(name = "soloist-retry") {
            // With no network there is nothing to try: as soon as it is back.
            if (!awaitNetwork()) Thread.sleep(wait)
            retryPending = false
            offlineRestartAt = System.currentTimeMillis()
            if (!_state.value.loggedIn && process?.isAlive == true && isWanted(app)) restart(app)
        }
    }

    /** Waits for the network when there is none, and a moment more; whether it had to. Blocking. */
    private fun awaitNetwork(): Boolean {
        if (!dev.lelonio.square.playback.NetworkWatch.gone) return false
        while (dev.lelonio.square.playback.NetworkWatch.gone) Thread.sleep(500)
        Thread.sleep(1_000)
        return true
    }

    private fun readLog(raw: String) {
        // Soloist colours its warnings: the codes are not part of what it says.
        val line = raw.replace(colour, "")
        if ("CURL error: 6" in line || "CURL error: 7" in line) afterFailedSignIn()
        if (VERBOSE_SOLOIST || line.startsWith("SQ") || " E [" in line || " W [" in line || "getAudioTransition" in line || "utomix" in line || "ransition" in line || "uepoint" in line ||
            "arration" in line || "lexicon" in line || " dj" in line || "DJ" in line || "Jam" in line ||
            codecLine.containsMatchIn(line) || bitrateLine.containsMatchIn(line)) Log.i(TAG, line)
        // Soloist's own crossfade, from the account's playback settings on
        // Spotify's side, which nothing here can turn off: while it makes
        // one, Square does not make a second over it.
        // The DJ's voice or the music, as Soloist prepares each piece.
        if ("GainCalculator" in line && "is_speech: true" in line) SoloistAudio.speechNext(true)
        if ("GainCalculator" in line && "is_speech: false" in line) SoloistAudio.speechNext(false)
        if ("calculateAutoTransition" in line && line.trimEnd().endsWith("YES")) _automixing.value = true
        if ("getAudioTransition: crossfade" in line) ownCrossfade = true
        if ("getAudioTransition: gapless" in line) ownCrossfade = false
        deviceLine.find(line)?.let {
            if (deviceId != it.groupValues[1]) syncQuality(it.groupValues[1])
            deviceId = it.groupValues[1]
            dev.lelonio.square.data.RemoteConnect.registerSdkDevice(it.groupValues[1])
        }
        socketLine.find(line)?.let { connect(it.groupValues[1].toInt()) }
        // Soloist's own mDNS finds no IPv4 address in the app sandbox: the
        // device is announced for it, so the Spotify app sees it to sign in.
        zeroconfLine.find(line)?.let { ZeroConf.announce(app, it.groupValues[1].toInt(), it.groupValues[2]) }
        expiresLine.find(line)?.let { m -> _setup.update { it.copy(expiresInDays = m.groupValues[1].toInt()) } }
        expiresLine.find(line)?.let { m ->
            if (m.groupValues[1].toInt() <= 0) Log.w(TAG, "this Soloist build has expired")
        }
        accountLine.find(line)?.let { m ->
            _setup.update { it.copy(account = m.groupValues[1], error = null) }
            // Signed in: with Soloist chosen, it is the engine from here on.
            prefs(app).edit().putString("account", m.groupValues[1]).apply()
            refresh(app)
        }
        // The bitrate is logged as the file opens, before the codec.
        bitrateLine.find(line)?.let {
            val value = it.groupValues[1].toInt()
            if (value > 0) {
                bitrate = value
                StreamQuality.stream(codec, value)
            }
        }
        codecLine.find(line)?.let {
            codec = it.groupValues[1]
            StreamQuality.stream(codec, bitrate)
        }
        if ("logged in as" in line && restarting) {
            restarting = false
            _restarted.update { it + 1 }
        }
    }

    /**
     * Present for the moment of a skip Square asked for: libpulse then takes
     * Soloist's cork as the change of song it is, not a pause, and dissolves
     * the old song into the new one.
     */
    fun skipFlag(context: Context) = File(context.applicationContext.cacheDir, "soloist-skip")

    // ------------------------------------------------------------- WebSocket

    private fun connect(port: Int) {
        val request = Request.Builder().url("ws://127.0.0.1:$port").build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                queueAsked = 0
                webSocket.send(JSONObject().put("type", "command").put("command", "get_queue").put("limit", 0).toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                // Each kind of message once, the first time it comes.
                runCatching { JSONObject(text).optString("type") }.getOrNull()?.let { type ->
                    if (unread.add(type)) Log.i(TAG, "Soloist sends $type: ${text.take(300)}")
                }
                runCatching { onEvent(JSONObject(text)) }
                    .onFailure { Log.w(TAG, "event not understood: $text", it) }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "socket failed: $t")
                if (socket === webSocket) socket = null
            }
        })
    }

    /**
     * Soloist signed in, as its WebSocket says. Signed in from the Spotify app
     * (the setup's last step), it says so there long before it writes "logged
     * in as" to its log, which it does at its next start: waited for, Soloist
     * became the engine only once the app was closed and opened again.
     */
    private fun signedIn(event: JSONObject) {
        if (signedInAccount(app) != null) return
        val name = listOf("username", "user", "canonical_username", "display_name")
            .firstNotNullOfOrNull { key -> event.optString(key).takeIf(String::isNotEmpty) }
            ?: _setup.value.account ?: "Spotify"
        Log.i(TAG, "signed in")
        _setup.update { it.copy(account = it.account ?: name, error = null) }
        prefs(app).edit().putString("account", name).apply()
        refresh(app)
    }

    /** Types of message seen from Soloist that are not read, said once each. */
    private val unread = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Asks Soloist where it is, every second while it plays: its word on the
     * position is right, and the player is put back on it at each answer.
     * What the player works out between two of Soloist's own reports (a song
     * ending into the next, an automix that brings the next one in at its own
     * cue point, a skip from a Jam's guest) could leave the time and the lyrics
     * off the music until something changed; asked, any such slip is gone
     * within a second.
     */
    private fun onEvent(event: JSONObject) {
        when (event.optString("type")) {
            "auth_state" -> {
                _state.update {
                    it.copy(loggedIn = event.optBoolean("logged_in"), active = event.optBoolean("is_active"))
                }
                if (event.optBoolean("logged_in")) signedIn(event)
            }
            // Soloist's own word on where the song is, sent when it re-reckons
            // it (a seek, a song starting, a transition): the anchor every
            // position on screen is worked out from.
            "position_sync" -> {
                anchor(event.optJSONObject("position"))?.let { told ->
                    _state.update { it.copy(anchor = held(fit(told), it.status), anchorUri = it.uri) }
                }
            }
            "playback_state", "state", "get_state" -> {
                signedIn(event)
                val item = event.optJSONObject("item")
                val uri = item?.optString("uri")?.takeIf(String::isNotEmpty)
                // Soloist's position runs on its own clock from its last
                // reckoning, not on the music: at a tempo set in Square it
                // falls behind what is heard, and after a song change it runs
                // from when Soloist started the song, the old song's buffer
                // before it is heard. Only its reckonings (position_sync) and a
                // song's first word are anchors; between them the music's own
                // clock is right, and this one only ever set the lyrics off.
                val changed = uri != _state.value.uri
                val now = System.currentTimeMillis()
                if (changed) songChanged(now, uri)
                if (uri != null && uri in ownList) ownPlayed.add(uri)
                val told = anchor(event.optJSONObject("position"))
                val options = event.optJSONObject("options")
                _state.update {
                    val status = event.optString("status", it.status)
                    // A song's first word, whatever came before: a song named a
                    // moment before by track_changed has no anchor of its own
                    // yet, and the old song's, kept, ran on into the new one.
                    val trusted = told != null && (changed || it.anchor == null || it.anchorUri != uri)
                    val anchor = when {
                        trusted -> fit(told)
                        changed -> null
                        else -> it.anchor
                    }
                    it.copy(
                        loggedIn = true,
                        status = status,
                        uri = uri,
                        song = item?.let(::song)?.takeIf { s -> s.uri.isNotEmpty() },
                        contextUri = event.optJSONObject("context")?.optString("uri")?.takeIf(String::isNotEmpty),
                        durationMs = duration(item),
                        anchor = held(anchor, status),
                        anchorUri = if (anchor != null) uri else null,
                        heard = heardAfter(it, changed, status),
                        songAt = if (changed) now else it.songAt,
                        active = event.optBoolean("is_active", it.active),
                        shuffle = options?.optBoolean("shuffle", it.shuffle) ?: it.shuffle,
                        smartShuffle = options?.let(::smart) ?: it.smartShuffle,
                        repeat = options?.optString("repeat", it.repeat) ?: it.repeat,
                    )
                }
                noteShuffle()
                afterStatus()
            }
            "track_changed" -> {
                val item = event.optJSONObject("item")
                val uri = item?.optString("uri")?.takeIf(String::isNotEmpty)
                val changed = uri != _state.value.uri
                val now = System.currentTimeMillis()
                if (changed) songChanged(now, uri)
                _state.update {
                    it.copy(
                        uri = uri,
                        song = item?.let(::song)?.takeIf { s -> s.uri.isNotEmpty() },
                        durationMs = duration(item),
                        trackSerial = it.trackSerial + 1,
                        // Another song: the last one's place is no place in
                        // it. Kept, the new song began where the old one was,
                        // and Soloist's first word on it, which comes next and
                        // looked like the same song's, was not taken. It
                        // starts from its beginning, as its first sound puts it
                        // (see fit), until Soloist's word on it, which is
                        // taken whatever it says. The same song again
                        // (repeated, or played anew) keeps its place until
                        // Soloist says where it starts.
                        anchor = if (changed) held(Anchor(0, now, 1.0), it.status) else it.anchor,
                        anchorUri = null,
                        heard = heardAfter(it, changed, it.status),
                        songAt = if (changed) now else it.songAt,
                    )
                }
                askQueue()
            }
            "playback_changed" -> {
                _state.update {
                    val status = event.optString("status", it.status)
                    it.copy(status = status, anchor = held(it.anchor, status), heard = heardAfter(it, false, status))
                }
                afterStatus()
            }
            "device_changed" -> _state.update { it.copy(active = event.optBoolean("is_active", it.active)) }
            "context_changed" -> _state.update {
                it.copy(contextUri = event.optJSONObject("context")?.optString("uri")?.takeIf(String::isNotEmpty))
            }
            "options_changed" -> event.optJSONObject("options")?.let { options ->
                _state.update {
                    it.copy(
                        shuffle = options.optBoolean("shuffle", it.shuffle),
                        smartShuffle = smart(options) ?: it.smartShuffle,
                        repeat = options.optString("repeat", it.repeat),
                    )
                }
                noteShuffle()
            }
            "queue_changed" -> {
                val previous = entries(event.optJSONArray("previous"))
                val upcoming = entries(event.optJSONArray("upcoming"))
                _state.update { it.copy(previous = previous, upcoming = upcoming) }
                Log.i(TAG, "queue: ${previous.size} before, ${upcoming.size} next (${upcoming.take(3).joinToString { it.source + " " + it.song.name }})")
                dropStaleHandQueue(previous, upcoming)
                // A broadcast is cut at ten either way; the whole of it is asked
                // for once it has changed.
                if (previous.size >= 10 || upcoming.size >= 10) askQueue()
            }
            "error" -> Log.w(TAG, "Soloist says: ${event.optString("message")}")
        }
    }

    /**
     * [anchor] as [status] has it: held where the music is while paused, and
     * let go on from there when it plays again. Buffering runs on: the music
     * libpulse holds ahead goes on being heard through a short wait, and the
     * music clock stops by itself when it runs out.
     */
    private fun held(anchor: Anchor?, status: String): Anchor? = when {
        anchor == null -> null
        runs(status) -> anchor.running()
        else -> anchor.held()
    }

    /**
     * Whether the song named is heard: a song just named only once its first
     * sound has gone out, unless it is going out already (a song that follows
     * the last one without a gap, which the player holds back itself).
     */
    private fun heardAfter(was: State, changed: Boolean, status: String): Boolean {
        if (!changed && was.heard) return true
        return status == "playing" && !SoloistAudio.gapOpen
    }

    /** After Soloist's status: a song heard and then paused is placed for good. */
    private fun afterStatus() {
        val now = _state.value
        if (now.heard && !runs(now.status)) songPlaced()
    }

    private var queueAsked = 0L

    /** Until when a list handed over from librespot may still bring a stale queue; see [dropHandQueueSoon]. */
    @Volatile
    private var handQueueStaleUntil = 0L

    /**
     * A list coming over from librespot is about to start here.
     *
     * The songs queued by hand are in that list already, those not yet heard
     * after the song it starts at. Soloist's own queue still holds them, too,
     * and also the ones librespot played: a queued song played from a
     * download was handed over before Soloist ever reached it, so Soloist
     * never let go of it. Started again here, Soloist went to that song
     * first, which was handed back to librespot, and the skip off it came
     * back to Soloist and the same song: a loop. So once the list is here,
     * Soloist's hand queue is emptied.
     */
    fun dropHandQueueSoon() {
        handQueueStaleUntil = System.currentTimeMillis() + 15_000
    }

    private fun dropStaleHandQueue(previous: List<QueueEntry>, upcoming: List<QueueEntry>) {
        if (System.currentTimeMillis() > handQueueStaleUntil) return
        if (!_state.value.active) return
        if (upcoming.none { it.source == "queue" && !isOwn(it) }) return
        handQueueStaleUntil = 0
        thread(name = "soloist-hand-queue") {
            // The whole queue, once it has all come: Soloist says the first
            // three songs, then ten, then the rest, and sent back as three it
            // was a queue of three songs.
            val now = whole()
            val stale = now.upcoming.filter { it.source == "queue" && !isOwn(it) }
            if (stale.isEmpty()) return@thread
            val kept = now.upcoming - stale.toSet()
            stale.forEach { queuedByHand.remove(it.song.uri) }
            Log.i(TAG, "hand queue taken out after a list came over: ${stale.size} songs")
            if (setQueue(now.previous.reversed(), kept)) expectQueue(kept)
        }
    }

    /** The whole queue, not the ten a broadcast carries. At most once a second. */
    fun askQueue() {
        val now = System.currentTimeMillis()
        if (now - queueAsked < 1000) return
        queueAsked = now
        command("get_queue", "limit" to 0)
    }

    private fun entries(list: JSONArray?): List<QueueEntry> =
        (0 until (list?.length() ?: 0)).mapNotNull { i ->
            val entry = list!!.optJSONObject(i) ?: return@mapNotNull null
            val item = entry.optJSONObject("item") ?: return@mapNotNull null
            val described = song(item)
            if (described.uri.isEmpty()) return@mapNotNull null
            val source = entry.optString("source")
            val provider = entry.optJSONObject("metadata")?.optString("provider").orEmpty()
            if (source !in seenSources) {
                seenSources.add(source)
                Log.i(TAG, "queue source seen: $source (provider $provider, keys ${entry.keys().asSequence().toList()})")
            }
            if (RECOMMENDED in source || provider == RECOMMENDED) recommended.add(described.uri)
            QueueEntry(entry.optString("uid", "$i:${described.uri}"), source, described)
        }

    /** Sources of queue entries already said in the log, for what smart shuffle adds. */
    private val seenSources = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Songs smart shuffle put in (Spotify's recommendations, not the
     * context's own): kept past the queue, so the one playing is known for
     * one too. Spotify marks them so, as its web player reads them.
     */
    val recommended: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    private const val RECOMMENDED = "enhanced_recommendation"

    /** A song out of Soloist's entity envelope. */
    private fun song(item: JSONObject): Song {
        val decorations = item.optJSONObject("decorations")
        fun nameOf(entity: JSONObject?) =
            entity?.optJSONObject("decorations")?.optJSONObject("identity")?.optString("name").orEmpty()
        val covers = decorations?.optJSONObject("visual_identity")?.optJSONArray("cover")
        val cover = (0 until (covers?.length() ?: 0)).mapNotNull { covers!!.optJSONObject(it) }
            .sortedBy { listOf("xlarge", "large", "default", "small").indexOf(it.optString("size")).let { r -> if (r < 0) 9 else r } }
            .firstOrNull()?.optString("url")?.takeIf(String::isNotEmpty)
        val creators = decorations?.optJSONArray("creators")
        val artists = (0 until (creators?.length() ?: 0)).mapNotNull { i ->
            val entity = creators!!.optJSONObject(i)?.optJSONObject("entity") ?: return@mapNotNull null
            nameOf(entity).takeIf(String::isNotEmpty)?.let { it to entity.optString("uri").takeIf(String::isNotEmpty) }
        }
        val parent = decorations?.optJSONObject("parent")?.optJSONObject("entity")
        val playback = decorations?.optJSONObject("playback")
        val ratings = playback?.optJSONArray("content_ratings")
        val explicit = (0 until (ratings?.length() ?: 0)).any {
            val rating = ratings!!.opt(it)
            (rating as? String ?: (rating as? JSONObject)?.toString()).orEmpty().contains("explicit", ignoreCase = true)
        }
        return Song(
            uri = item.optString("uri"),
            name = decorations?.optJSONObject("identity")?.optString("name").orEmpty(),
            artists = artists,
            album = nameOf(parent),
            albumUri = parent?.optString("uri")?.takeIf(String::isNotEmpty),
            coverUrl = cover,
            durationMs = playback?.optLong("duration_ms") ?: 0,
            explicit = explicit,
        )
    }

    private fun duration(item: JSONObject?): Long =
        item?.optJSONObject("decorations")?.optJSONObject("playback")?.optLong("duration_ms") ?: 0L

    private fun anchor(position: JSONObject?): Anchor? = position?.let {
        if (!it.has("position_ms")) return null
        Anchor(it.optLong("position_ms"), it.optLong("timestamp_ms", System.currentTimeMillis()), it.optDouble("speed", 1.0))
    }

    private fun command(name: String, vararg fields: Pair<String, Any>) {
        val message = JSONObject().put("type", "command").put("command", name)
        fields.forEach { (k, v) -> message.put(k, v) }
        val sent = socket?.send(message.toString()) ?: false
        if (!sent) Log.w(TAG, "not sent, no socket: $name")
    }

    /**
     * Makes Soloist the account's player, as its `activate` does, and waits
     * for it to say so and for its queue to come in. Blocking; false if it
     * did not become active within a few seconds.
     */
    fun activate(): Boolean {
        if (_state.value.active) return true
        command("activate")
        val until = System.currentTimeMillis() + 4_000
        while (!_state.value.active && System.currentTimeMillis() < until) Thread.sleep(100)
        if (!_state.value.active) {
            Log.w(TAG, "activate: Soloist did not become the account's player")
            return false
        }
        Log.i(TAG, "activate: Soloist is the account's player")
        settled()
        return true
    }

    fun resume() = command("play")
    fun pause() = command("pause")
    fun next() = command("skip_next")
    fun previous() = command("skip_prev")
    fun seek(positionMs: Long) {
        // A place chosen: the music after the seek's flush is that place, not
        // the song's beginning.
        songPlaced()
        command("seek", "position_ms" to positionMs)
    }
    /**
     * Whether shuffle is on, as the listener last had it: every play says so,
     * as Spotify's app does. A play that always said "off" turned shuffle off
     * each time Square sent one by itself: after a song played from a
     * download, after a restart, for the shuffle button of a page.
     *
     * Kept across starts, as Spotify's own is.
     */
    @Volatile
    private var shuffle: Boolean? = null

    /** When [shuffle] was last set here (elapsed realtime): Soloist's word from before it is old. */
    @Volatile
    private var shuffleSetAt = 0L

    fun shuffleWanted(context: Context): Boolean =
        shuffle ?: prefs(context).getBoolean("shuffle", false).also { shuffle = it }

    fun wantShuffle(context: Context, on: Boolean) {
        shuffle = on
        shuffleSetAt = android.os.SystemClock.elapsedRealtime()
        prefs(context).edit().putBoolean("shuffle", on).apply()
    }

    /**
     * Shuffle turned on or off from elsewhere (Spotify's app, a Jam): kept.
     * Only from a Soloist that is the account's player with a song: one just
     * started says "off" before it has been sent anything.
     */
    private fun noteShuffle() {
        val now = _state.value
        if (!now.active || now.uri == null) return
        if (android.os.SystemClock.elapsedRealtime() - shuffleSetAt < SHUFFLE_SETTLE_MS) return
        if (shuffleWanted(app) != now.shuffle) wantShuffle(app, now.shuffle)
    }

    /** How long Soloist may take to say the shuffle mode it was just given. */
    private const val SHUFFLE_SETTLE_MS = 8_000L

    /**
     * Shuffle on or off as Spotify's app turns it: a Connect `set_options`,
     * smart shuffle off with it. To Soloist as the account's player only: sent
     * to one that is not, it emptied what Soloist held. The next play says it.
     */
    fun setShuffle(on: Boolean) {
        wantShuffle(app, on)
        connectWork.execute { if (_state.value.active) setShuffleMode(on, false) }
    }

    /** One after another, off the caller's thread: Connect commands Square sends as Spotify's app does. */
    private val connectWork = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** The `options` every command of Spotify's app carries. */
    private fun connectOptions(override: Boolean = false) = JSONObject()
        .put("override_restrictions", override)
        .put("only_for_local_device", false)
        .put("system_initiated", false)

    /** A Connect command to Soloist with [fields], as Spotify's app sends it. Blocking. */
    private fun connect(endpoint: String, fields: JSONObject.() -> Unit): Boolean {
        val device = deviceId ?: return false
        val command = JSONObject().put("endpoint", endpoint).apply(fields)
            .put("options", connectOptions())
            .put("logging_params", JSONObject())
        return runCatching {
            dev.lelonio.square.nativecore.NativeBridge.remoteCommand(device, JSONObject().put("command", command).toString())
        }.onFailure { Log.w(TAG, "$endpoint not sent: ${it.message}") }.isSuccess
    }

    /**
     * Smart shuffle as the listener last chose it, kept from one context to
     * the next (a play turns it off on Soloist); see SoloistPlayer.send.
     */
    @Volatile var smartWanted = false

    /** Whether [options] (Soloist's word on them) have smart shuffle on; null when they do not say. */
    private fun smart(options: JSONObject): Boolean? =
        options.optJSONObject("modes")?.optString("context_enhancement")?.takeIf(String::isNotEmpty)
            ?.let { it == SMART_SHUFFLE_MODE }

    /**
     * Shuffle, smart or plain, or off: the Connect `set_options` Spotify's
     * own players send, which Soloist's local commands have no word for.
     * Smart shuffle is shuffle with Spotify's recommendations mixed in, the
     * mode the web player sets as `context_enhancement`. Blocking.
     */
    fun setShuffleMode(shuffle: Boolean, smart: Boolean): Boolean {
        val device = deviceId ?: return false
        wantShuffle(app, shuffle || smart)
        // Not the account's player: the next play says it; see [setShuffle].
        if (!_state.value.active && !smart) return true
        val body = JSONObject().put(
            "command",
            JSONObject()
                .put("endpoint", "set_options")
                .put("shuffling_context", shuffle || smart)
                .put("modes", JSONObject().put("context_enhancement", if (smart) SMART_SHUFFLE_MODE else "NONE"))
                .put("options", connectOptions())
                .put("logging_params", JSONObject()),
        )
        // Twice: asked while Soloist is still opening a context it was just
        // sent, the command went unanswered.
        repeat(2) { attempt ->
            val sent = runCatching { dev.lelonio.square.nativecore.NativeBridge.remoteCommand(device, body.toString()) }
            if (sent.isSuccess) {
                Log.i(TAG, "shuffle mode set: ${if (smart) "smart" else if (shuffle) "on" else "off"}")
                return true
            }
            val message = sent.exceptionOrNull()?.message.orEmpty()
            Log.w(TAG, "shuffle mode not set (try ${attempt + 1}): $message")
            // Refused outright: no second try changes that.
            if ("403" in message) return false
            Thread.sleep(1_000)
        }
        return false
    }

    /**
     * Straight to one song of Soloist's queue, as Spotify's apps jump to a song
     * in the list of what is next: a Connect skip naming it.
     */
    fun skipTo(entry: QueueEntry): Boolean {
        val device = deviceId ?: return false
        val track = JSONObject().put("uri", entry.song.uri).put("uid", entry.uid)
        val body = JSONObject().put("command", JSONObject().put("endpoint", "skip_next").put("track", track))
        return runCatching { dev.lelonio.square.nativecore.NativeBridge.remoteCommand(device, body.toString()) }
            .onFailure { Log.w(TAG, "skip did not reach Soloist", it) }
            .isSuccess
    }

    /**
     * Soloist's own queue gone on with at [uri], the song it is on or one to
     * come. False when it is neither, or the skip was refused. Blocking.
     */
    fun goOnAt(uri: String, paused: Boolean): Boolean {
        val now = _state.value
        playGeneration.incrementAndGet()
        if (now.uri == uri) {
            seek(0)
        } else {
            val at = now.upcoming.indexOfFirst { it.song.uri == uri }
            if (at < 0 || !skipTo(now.upcoming[at])) return false
            // Queued by hand and heard already, on librespot: gone from the
            // queue as the skip passes it, or taken out here. Only those.
            val passed = now.upcoming.take(at).filter { it.source == "queue" }.mapTo(HashSet()) { it.uid }
            if (passed.isNotEmpty()) connectWork.execute {
                val left = whole()
                val kept = left.upcoming.filterNot { it.source == "queue" && it.uid in passed }
                if (kept.size < left.upcoming.size && setQueue(left.previous.reversed(), kept)) expectQueue(kept)
            }
        }
        if (paused) pause() else resume()
        return true
    }

    /** A track into Soloist's own queue, played after the current one. */
    fun addToQueue(uri: String): Unit {
        queuedByHand.add(uri)
        // As Spotify's app queues a song: the whole queue sent back with it
        // after what was queued before, ahead of the context's songs.
        connectWork.execute {
            val now = whole()
            val upcoming = now.upcoming
            val at = upcoming.indexOfFirst { it.source != "queue" }.let { if (it < 0) upcoming.size else it }
            val added = QueueEntry(uid = "", source = "queue", song = Song(uri = uri, name = "", artists = emptyList(), album = "", coverUrl = null, durationMs = 0))
            if (!setQueue(now.previous.reversed(), upcoming.take(at) + added + upcoming.drop(at), edit = false)) {
                command("add_to_queue", "uri" to uri)
            }
        }
    }

    /** Songs put in the queue by hand, never smart shuffle's however Soloist labels them. */
    val queuedByHand: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    /** Repeat as Spotify's app sets it: one `set_options`, the song's repeat with the context's on. */
    fun setRepeat(mode: String) {
        connectWork.execute {
            connect("set_options") {
                put("repeating_track", mode == "track")
                put("repeating_context", mode != "off")
            }
        }
    }

    /**
     * Starts a list of songs on Soloist, at one of them and a time.
     *
     * A Connect `play` from the Spotify engine's session, with the songs as
     * the context's own pages: what Spotify's apps send a speaker, and what
     * the WebSocket, which takes one URI, cannot say. Blocking; call it off
     * the main thread.
     */
    fun playList(uris: List<String>, index: Int, positionMs: Long, paused: Boolean, source: String? = null): Boolean {
        val tracks = JSONArray().apply { uris.forEach { put(JSONObject().put("uri", it)) } }
        // Named after where the songs came from, so another device the
        // playback is moved to can load it: a context only this app knows
        // (spotify:internal:...) cannot be opened anywhere else, and a transfer
        // of it failed. The songs and their order are the pages either way.
        // A song's own URI as the name made Soloist play that song alone and
        // drop the pages: a list is named after where it came from, or after
        // this app's own list.
        val name = source ?: LIST_CONTEXT
        val context = JSONObject()
            .put("uri", name)
            .put("url", "context://$name")
            .put("metadata", JSONObject())
            .put("pages", JSONArray().put(JSONObject().put("tracks", tracks)))
        return play(context, uris[index], index, positionMs, paused)
    }

    /**
     * Starts a playlist, an album or an artist on Soloist as Spotify knows it,
     * at one of its songs: the account then shows that context everywhere, the
     * desktop app included, and Soloist finds it again when it next starts.
     */
    fun playContext(
        contextUri: String,
        uris: List<String>,
        index: Int,
        positionMs: Long,
        paused: Boolean,
        /** Spotify's name for the order the page shows it in; see [ContextSort]. */
        sorting: String? = null,
    ): Boolean {
        // The songs go with it as the context's pages: left to resolve the
        // playlist itself, Soloist at times played the song alone with
        // nothing after it (the playlist's first one, every time).
        val tracks = JSONArray().apply { uris.forEach { put(JSONObject().put("uri", it)) } }
        val context = JSONObject()
            .put("uri", contextUri)
            .put("url", "context://$contextUri")
            .put("metadata", JSONObject().apply { if (sorting != null) put("sorting.criteria", sorting) })
            .put("pages", JSONArray().put(JSONObject().put("tracks", tracks)))
        // Sorted, Soloist puts the playlist in its order itself, and an index
        // into the songs sent along points at another song once it has: the
        // song picked was skipped for the first of the list. Found by its uri
        // alone, it is the one picked wherever the sort puts it.
        return play(context, uris[index], if (sorting != null) BY_URI else index, positionMs, paused)
    }

    /**
     * A context of Spotify's (a playlist, an album, an artist, the liked
     * songs) as Spotify's own app plays it, read from the account while it
     * did: the context alone, Soloist resolving its songs itself, the song
     * found by its uri, and the order the page shows named. Soloist then has
     * the whole context in that order, every song after the one picked is
     * the context's, and what comes after its end is Spotify's autoplay, as
     * in Spotify's app.
     *
     * Sent with a window of its songs as the context's pages instead, the
     * context ended where the window did: Soloist went on with songs of its
     * own choosing from there, songs that were never in the playlist.
     */
    fun playSpotifyContext(
        contextUri: String,
        trackUri: String,
        positionMs: Long,
        paused: Boolean,
        sorting: String? = null,
    ): Boolean {
        val context = JSONObject()
            .put("uri", contextUri)
            .put("url", "context://$contextUri")
            .put("metadata", JSONObject().apply { if (sorting != null) put("sorting.criteria", sorting) })
        return play(context, trackUri, BY_URI, positionMs, paused, featureOf(contextUri), contextUri)
    }

    /** What Spotify's app names as where a play of [contextUri] came from. */
    private fun featureOf(contextUri: String): String = when {
        contextUri.startsWith("spotify:playlist:") -> "playlist"
        contextUri.startsWith("spotify:album:") -> "album"
        contextUri.startsWith("spotify:artist:") -> "artist"
        contextUri.endsWith(":collection") -> "your_library"
        else -> "square"
    }

    /**
     * One song as a context of its own, as Spotify's app plays a song picked
     * from search: Soloist's autoplay follows it. The way in for a list of
     * Square's own, which Soloist no longer takes under a name of Square's
     * ("Link is not a valid list uri"): the song, then the rest as its queue;
     * see [queueAfter].
     */
    fun playTrack(trackUri: String, positionMs: Long, paused: Boolean): Boolean {
        val context = JSONObject()
            .put("uri", trackUri)
            .put("url", "context://$trackUri?spotify-apply-lenses=autoplay")
            .put("metadata", JSONObject())
        return play(context, trackUri, 0, positionMs, paused)
    }

    /**
     * [uris] as the queue after [trackUri], once Soloist plays it: the rest of
     * a list of Square's own, ahead of the autoplay. Blocking.
     */
    fun queueAfter(trackUri: String, uris: List<String>): Boolean {
        if (uris.isEmpty()) return true
        val until = System.currentTimeMillis() + 8_000
        while (_state.value.uri != trackUri && System.currentTimeMillis() < until) Thread.sleep(150)
        if (_state.value.uri != trackUri) {
            Log.w(TAG, "queue not set: $trackUri never started")
            return false
        }
        // Once the play is Soloist's on the account (its queue revision is
        // read from there).
        Thread.sleep(500)
        // Songs queued by hand stay ahead of it; what an earlier list of
        // Square's own left goes.
        val hand = settled().upcoming.filter { it.source == "queue" && !isOwn(it) }
        val next = hand + uris.map(::queued)
        val set = setQueue(emptyList(), next)
        if (set) {
            ownList = uris
            ownPlayed.clear()
            ownPlayed.add(trackUri)
            expectQueue(next)
        }
        return set
    }

    /**
     * The rest of the list of Square's own playing now, in its order, as
     * [queueAfter] queued it: Spotify's shuffle mixes up a context and never
     * the queue, so these are mixed up, and put back, here.
     */
    @Volatile
    private var ownList: List<String> = emptyList()

    /**
     * The songs of [ownList] heard so far. Soloist gives out the first ten
     * songs of its queue and seldom the rest, so what is left of the list is
     * worked out here rather than read back.
     */
    private val ownPlayed: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    private fun ownEntries(entries: List<QueueEntry>, list: List<String> = ownList): Pair<List<QueueEntry>, List<QueueEntry>> {
        val own = list.toSet()
        return entries.partition { isOwn(it) && it.song.uri in own }
    }

    /**
     * The state once its queue has stopped arriving: Soloist sends the first
     * ten songs and the rest a moment later, and a queue set from the ten
     * left the rest of the list out of it. Blocking.
     */
    private fun settled(): State {
        val until = System.currentTimeMillis() + 2_500
        var last = _state.value.upcoming
        var since = System.currentTimeMillis()
        while (System.currentTimeMillis() < until) {
            Thread.sleep(100)
            val now = _state.value.upcoming
            if (now != last) {
                last = now
                since = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - since >= 600) {
                break
            }
        }
        return _state.value
    }

    /**
     * The state with the whole of Soloist's queue. After a change it says the
     * first three songs, then ten, then all of them, and an edit sent back
     * made on the first few left the queue at those. At once when it is
     * already longer than a first word can be. Blocking.
     */
    fun whole(): State {
        val now = _state.value
        if (now.upcoming.size > FIRST_WORDS) return now
        queueAsked = 0
        askQueue()
        return settled()
    }

    /** The most songs Soloist gives before the whole of its queue; see [whole]. */
    private const val FIRST_WORDS = 10

    /**
     * Shuffle turned on or off over a list of Square's own: its queued songs
     * mixed up, or back in the list's order. Songs queued by hand stay first.
     */
    fun reorderOwnList(shuffled: Boolean) {
        if (ownList.isEmpty()) return
        thread(name = "soloist-own-shuffle") {
            // After Soloist has taken the mode, which sends its queue again.
            Thread.sleep(400)
            val now = settled()
            val left = ownList.filter { it !in ownPlayed }
            if (left.size < 2) return@thread
            val (_, others) = ownEntries(now.upcoming)
            val reordered = (if (shuffled) left.shuffled() else left).map(::queued)
            val (hand, rest) = others.partition { it.source == "queue" }
            val next = hand + reordered + rest
            Log.i(TAG, "own list ${if (shuffled) "mixed up" else "back in order"}: ${left.size} songs")
            if (setQueue(now.previous.reversed(), next)) expectQueue(next)
        }
    }

    /**
     * The list of Square's own taken out of the queue: smart shuffle plays
     * the playlist it came from instead, and the queue stays ahead of any
     * context, so its eighty songs were still played first.
     */
    fun dropOwnList() {
        val now = settled()
        val (mine, others) = now.upcoming.partition(::isOwn)
        ownList = emptyList()
        if (mine.isEmpty()) return
        Log.i(TAG, "own list taken out of the queue: ${mine.size} songs")
        keepOnlyHand(now, others)
    }

    /**
     * Soloist's queue in a new order, or with songs taken out: a Connect
     * `set_queue` to its device, as the Spotify app sends when its queue is
     * edited. [previous] oldest first, [next] next first. Blocking; call it
     * off the main thread.
     */
    fun setQueue(previous: List<QueueEntry>, next: List<QueueEntry>, edit: Boolean = true): Boolean =
        setQueueOn(deviceId ?: return false, previous, next, edit)

    /** [setQueue] on any of the account's devices, [device] by its Connect id. */
    private fun setQueueOn(device: String, previous: List<QueueEntry>, next: List<QueueEntry>, edit: Boolean = true): Boolean {
        // Refused (403, "queue_revision_mismatch") when the queue changed
        // between reading its revision and sending: right after a play, the
        // account's state still names the one before it. Read again and sent
        // again, a few times, a moment apart.
        repeat(QUEUE_TRIES - 1) {
            when (setQueueOnce(device, previous, next, edit)) {
                true -> return true
                null -> Thread.sleep(400)
                false -> return false
            }
        }
        return setQueueOnce(device, previous, next, edit) == true
    }

    /** One try of [setQueueOn]: null when refused for a stale revision. */
    private fun setQueueOnce(device: String, previous: List<QueueEntry>, next: List<QueueEntry>, edit: Boolean): Boolean? {
        val revision = runCatching {
            JSONObject(dev.lelonio.square.nativecore.NativeBridge.remoteState())
                .takeIf { it.optString("activeDevice") == device }
                ?.optString("queueRevision")
        }.getOrNull().orEmpty()
        fun tracks(entries: List<QueueEntry>) = JSONArray().apply {
            entries.forEach { entry ->
                // A song being queued now, as Spotify's app adds one: its
                // URI and the mark, no uid; Soloist gives it one.
                if (entry.uid.isEmpty()) {
                    put(JSONObject().put("uri", entry.song.uri).put("metadata", JSONObject().put("is_queued", "true")))
                    return@forEach
                }
                put(
                    JSONObject()
                        .put("uri", entry.song.uri)
                        .put("uid", entry.uid)
                        .put("provider", entry.source)
                        .put(
                            "metadata",
                            JSONObject().apply { if (entry.source == "queue") put("is_queued", "true") },
                        ),
                )
            }
        }
        val body = JSONObject().put(
            "command",
            JSONObject()
                .put("endpoint", "set_queue")
                .put("next_tracks", tracks(next))
                .put("prev_tracks", tracks(previous))
                .put("queue_revision", revision)
                // Spotify's app overrides the restrictions when it moves or
                // takes out songs, not when it queues one.
                .put("options", connectOptions(override = edit))
                .put("logging_params", JSONObject()),
        )
        Log.i(TAG, "queue set: ${previous.size} before, ${next.size} next (revision ${revision.take(8)})")
        val sent = runCatching { dev.lelonio.square.nativecore.NativeBridge.remoteCommand(device, body.toString()) }
        val message = sent.exceptionOrNull()?.message ?: return true
        Log.w(TAG, "queue not set: $message")
        return if ("403" in message) null else false
    }

    /**
     * Where a paused song was sent to: Soloist, paused, says nothing of the
     * new place, and the time showed the start of the song until play.
     */
    fun expectPosition(positionMs: Long) {
        _state.update {
            if (it.playing) it else it.copy(anchor = Anchor(positionMs, System.currentTimeMillis(), 0.0), anchorUri = it.uri)
        }
    }

    /**
     * A play about to be sent: every play still asking (its retries) gives
     * way at once, as the song picked last is the one that counts.
     */
    fun supersedePlays() {
        playGeneration.incrementAndGet()
    }

    /** Shows a queue edited here until Soloist reports it, which it does a moment later. */
    fun expectQueue(next: List<QueueEntry>) {
        _state.update { it.copy(upcoming = next) }
    }

    /**
     * Where the list Soloist plays came from (a playlist, an album), when it
     * is Square's own list of it: what another device is told it plays, as it
     * cannot open this app's.
     */
    @Volatile
    var listSource: String? = null

    /** The list Square plays when it is not a context of Spotify's. */
    const val LIST_CONTEXT = "spotify:internal:square"

    /**
     * Square's list started on another Connect device, as on Soloist: the
     * songs as the context's pages. For a device the Web API will not start
     * ("Restriction violated", a phone's Spotify app). Blocking.
     */
    fun playListOn(device: String, uris: List<String>, index: Int, positionMs: Long, source: String? = null): Boolean {
        if (uris.isEmpty()) return false
        val at = index.coerceIn(uris.indices)
        Log.i(TAG, "play on $device: ${uris.size} songs at ${uris[at]}, $positionMs ms")
        if (device == deviceId) playStart = uris[at] to positionMs
        val shuffled = ::app.isInitialized && shuffleWanted(app)
        if (source == null) {
            // A list of Square's own: refused under a name of Square's by
            // Spotify's own app as by Soloist (403). The song on its own, as a
            // song from search, then the rest as its queue.
            val song = uris[at]
            val context = JSONObject()
                .put("uri", song)
                .put("url", "context://$song?spotify-apply-lenses=autoplay")
                .put("metadata", JSONObject())
            val sent = runCatching {
                dev.lelonio.square.nativecore.NativeBridge.remoteCommand(device, playBody(context, song, 0, positionMs, false, shuffled = shuffled).toString())
            }.onFailure { Log.w(TAG, "play on $device refused: ${it.message}") }.isSuccess
            val rest = uris.drop(at + 1)
            if (sent && rest.isNotEmpty()) thread(name = "queue-on-device") { queueOn(device, song, rest) }
            return sent
        }
        val tracks = JSONArray().apply { uris.forEach { put(JSONObject().put("uri", it)) } }
        val context = JSONObject()
            .put("uri", source)
            .put("url", "context://$source")
            .put("metadata", JSONObject())
            .put("pages", JSONArray().put(JSONObject().put("tracks", tracks)))
        return runCatching {
            dev.lelonio.square.nativecore.NativeBridge.remoteCommand(device, playBody(context, uris[at], at, positionMs, false, shuffled = shuffled).toString())
        }.onFailure { Log.w(TAG, "play on $device refused: ${it.message}") }.isSuccess
    }

    /**
     * [uris] as [device]'s queue after [song], once the account says it plays
     * it. Blocking.
     */
    private fun queueOn(device: String, song: String, uris: List<String>): Boolean {
        val until = System.currentTimeMillis() + 8_000
        fun playing() = runCatching {
            JSONObject(dev.lelonio.square.nativecore.NativeBridge.remoteState())
                .let { it.optString("activeDevice") == device && it.optString("uri") == song }
        }.getOrDefault(false)
        while (!playing() && System.currentTimeMillis() < until) Thread.sleep(200)
        if (!playing()) {
            Log.w(TAG, "queue not set on $device: $song never started there")
            return false
        }
        return setQueueOn(device, emptyList(), uris.map(::queued))
    }

    /**
     * A song of a list of Square's own, queued as Spotify's apps queue one,
     * under a uid that starts with [OWN_UID]: told apart from those queued by
     * hand by that alone, so whatever is left of one after another play (or
     * after Soloist has started again, the queue coming back from the
     * account) is found and taken out; see [dropOwnLeftovers].
     */
    private fun queued(uri: String) = QueueEntry(ownUid(), "queue", Song(uri))

    private const val OWN_UID = "5c0a5c0a"

    /** How many times a queue refused for a stale revision is sent; see setQueueOn. */
    private const val QUEUE_TRIES = 4

    /** A uid for a song Square puts in Soloist's queue itself; see [queued]. */
    fun ownUid() = OWN_UID + java.util.UUID.randomUUID().toString().replace("-", "").take(8)

    /**
     * Put in the queue by Square, not by hand: a list of Square's own, or
     * songs carrying on past one (Soloist takes those as queued too). Also
     * the `sq` uids those had before, still in queues kept by the account.
     */
    private fun isOwn(entry: QueueEntry) =
        entry.source != "context" && (entry.uid.startsWith(OWN_UID) || LEGACY_UID.matches(entry.uid))

    private val LEGACY_UID = Regex("sq\\d+")

    /**
     * What a list of Square's own left in the queue taken out, once Soloist
     * plays [trackUri]: Spotify keeps the queue ahead of any context, as its
     * app does with songs queued by hand, so a playlist played after one
     * went on with that list's songs first. Blocking.
     */
    fun dropOwnLeftovers(trackUri: String?): Boolean {
        // With no song to wait for, from what is playing now, before a play.
        if (trackUri != null) {
            val until = System.currentTimeMillis() + 8_000
            while (_state.value.uri != trackUri && System.currentTimeMillis() < until) Thread.sleep(150)
            if (_state.value.uri != trackUri) return false
        }
        // Before a play, from the queue as it stands, and nothing to wait for
        // with none of the list's songs in it: every play waited on it.
        // False when it could not look: Soloist not yet the account's
        // player, its queue not yet its own to read.
        val now = if (trackUri == null) _state.value.takeIf { it.active } ?: return false else settled()
        val (mine, others) = now.upcoming.partition(::isOwn)
        if (mine.isEmpty()) return true
        ownList = emptyList()
        Log.i(TAG, "own list left in the queue taken out: ${mine.size} songs")
        keepOnlyHand(now, others)
        return true
    }

    /**
     * The queue left with the songs queued by hand in [others] alone. Only
     * those are sent: the context's songs go on as Soloist has them. Sent
     * with them, they were the ten or so Soloist had given out, and the
     * context ended there, with songs of Soloist's choosing after.
     */
    private fun keepOnlyHand(now: State, others: List<QueueEntry>) {
        val hand = others.filter { it.source == "queue" }
        setQueue(now.previous.reversed(), hand)
    }

    /**
     * Spotify's DJ, started as Spotify's own apps start it: the DJ's playlist
     * resolved through its session service, from the "dj" feature. Soloist
     * then fetches the songs, says the lines between them and carries on by
     * itself, as nothing does for it when the DJ is sent as a list of songs.
     */
    fun playDj(paused: Boolean): Boolean {
        val uri = dev.lelonio.square.data.Catalog.DJ_URI
        val context = JSONObject()
            .put("uri", uri)
            .put("url", "hm://lexicon-session-provider/context-resolve/v2/session?contextUri=$uri")
            .put("metadata", JSONObject())
        return play(context, "", -1, 0, paused, feature = "dj")
    }

    private fun playBody(
        context: JSONObject,
        trackUri: String,
        index: Int,
        positionMs: Long,
        paused: Boolean,
        feature: String = "square",
        viewUri: String? = null,
        shuffled: Boolean = false,
    ): JSONObject =
        JSONObject().put(
            "command",
            JSONObject()
                .put("endpoint", "play")
                .put("context", context)
                .put(
                    "play_origin",
                    JSONObject().put("feature_identifier", feature).put("feature_version", "1")
                        .apply { if (viewUri != null) put("view_uri", viewUri) },
                )
                // As Spotify's app sends a song picked in a list, field for
                // field (read off a Connect device it played on): the repeat
                // left as it is, the queue kept, the context replaced.
                .put(
                    "options",
                    JSONObject()
                        .put("always_play_something", false)
                        // The index is into the pages sent along, so the two
                        // agree; none for a context Soloist resolves itself.
                        .put(
                            "skip_to",
                            when {
                                index == BY_URI -> JSONObject().put("track_uri", trackUri)
                                index < 0 -> JSONObject()
                                else -> JSONObject().put("track_index", index).put("track_uri", trackUri)
                            },
                        )
                        .apply { if (positionMs > 0) put("seek_to", positionMs) }
                        .put("initially_paused", paused)
                        .put("system_initiated", false)
                        .put("player_options_override", JSONObject().put("shuffling_context", shuffled))
                        .put("suppressions", JSONObject())
                        .put("prefetch_level", "none")
                        .put("audio_stream", "default")
                        .put("session_id", "")
                        .put("license", "premium"),
                )
                .put(
                    "play_options",
                    JSONObject()
                        .put("override_restrictions", false)
                        .put("only_for_local_device", false)
                        .put("system_initiated", false)
                        .put("reason", "interactive")
                        .put("operation", "replace")
                        .put("trigger", "immediately"),
                ),
        )

    /**
     * Waits [ms] between two tries of a play, or less: false as soon as a
     * later play has been sent. Slept through whole, a song picked while the
     * last one was still being asked for waited up to three seconds behind it.
     */
    private fun waitUnlessSuperseded(generation: Int, ms: Long): Boolean {
        val until = System.currentTimeMillis() + ms
        while (true) {
            if (playGeneration.get() != generation) return false
            val left = until - System.currentTimeMillis()
            if (left <= 0) return true
            try {
                Thread.sleep(minOf(left, 50L))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    /**
     * Shuffle turned on for the play just sent, once Soloist has it. What the
     * play itself says of the shuffle Soloist does not take: it answered
     * "shuffle: false" to a play that asked for it, and the list was played in
     * its order from there.
     */
    private fun shuffleOncePlaying(generation: Int) = connectWork.execute {
        val from = _state.value.trackSerial
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until && !(_state.value.active && _state.value.trackSerial != from)) Thread.sleep(100)
        if (playGeneration.get() != generation || !shuffleWanted(app) || _state.value.shuffle) return@execute
        setShuffleMode(true, false)
    }

    private fun play(
        context: JSONObject,
        trackUri: String,
        index: Int,
        positionMs: Long,
        paused: Boolean,
        feature: String = "square",
        viewUri: String? = null,
    ): Boolean {
        val device = deviceId ?: return false
        val generation = playGeneration.incrementAndGet()
        _automixing.value = false
        // Whatever this plays, the list queued for the last one is not it.
        ownList = emptyList()
        Log.i(TAG, "play $trackUri of ${context.optString("uri")} at $positionMs ms${if (shuffleWanted(app)) ", shuffled" else ""}${if (paused) ", paused" else ""}")
        playStart = trackUri.takeIf { it.isNotEmpty() }?.let { it to positionMs }
        // The DJ has an order of its own.
        val shuffled = feature != "dj" && shuffleWanted(app)
        shuffleSetAt = android.os.SystemClock.elapsedRealtime()
        val body = playBody(context, trackUri, index, positionMs, paused, feature, viewUri, shuffled)
        // Refused while Soloist's device is still being registered with the
        // account (a 502 right after it logs in): asked again for a while.
        // A device the account no longer knows (404, 410) is not a matter of
        // waiting: three of those and Soloist is started again at once, rather
        // than leaving the music stopped for the half minute of all eight.
        var unknown = 0
        // Refused for what it is (403: "Command yielded context player error"
        // in Soloist's log), not for where it is going: no new run makes
        // Soloist take it, and starting it again for this only went round
        // every half minute with the music stopped.
        var forbidden = 0
        var attempt = -1
        while (true) {
            attempt++
            // Eight tries, and for as long as a new run is still being made
            // known to Spotify.
            if (attempt >= 8 && System.currentTimeMillis() - runStartedAt > REGISTER_GRACE_MS) break
            // A later play (another song picked meanwhile) is the one that
            // counts: this one gives way rather than going on asking, and
            // starting Soloist again under the new one. Three at once, each
            // starting it again in turn, kept it down for half a minute.
            if (playGeneration.get() != generation) {
                Log.i(TAG, "play of $trackUri given up for a later one")
                return false
            }
            val sent = runCatching { dev.lelonio.square.nativecore.NativeBridge.remoteCommand(device, body.toString()) }
            // No network: not asked again and again, and Soloist not started
            // anew for refusing. It goes out once there is one.
            if (!sent.isSuccess && dev.lelonio.square.playback.NetworkWatch.gone) {
                Log.i(TAG, "play of $trackUri waits for the network")
                while (dev.lelonio.square.playback.NetworkWatch.gone) {
                    if (!waitUnlessSuperseded(generation, 500)) return false
                }
                attempt = -1
                continue
            }
            if (sent.isSuccess) {
                if (shuffled && !smartWanted) shuffleOncePlaying(generation)
                return true
            }
            val message = sent.exceptionOrNull()?.message.orEmpty()
            Log.w(TAG, "play did not reach Soloist (try ${attempt + 1}): $message")
            // Not in the first half minute of a run: Spotify takes that long
            // to know a device just signed in, and answers 404 and 410 for it
            // meanwhile. Counted then, each new run was started again before
            // it was known, and the next the same, round and round.
            if (("404" in message || "410" in message) && System.currentTimeMillis() - runStartedAt > REGISTER_GRACE_MS) unknown++
            // Gone from the account's devices altogether: Soloist drops out of
            // Connect after another device has taken the playback from it, and
            // no wait brings it back; a new run does, at once.
            if (("404" in message || "410" in message) && System.currentTimeMillis() - runStartedAt > REGISTER_GRACE_MS &&
                dev.lelonio.square.data.RemoteConnect.devices.value.isNotEmpty() &&
                dev.lelonio.square.data.RemoteConnect.devices.value.none { it.id == device }
            ) {
                Log.w(TAG, "Soloist is no longer among the account's devices")
                break
            }
            if (unknown >= 3) break
            if ("403" in message) forbidden++ else forbidden = 0
            if (forbidden >= 3) {
                Log.w(TAG, "Soloist will not play $trackUri of ${context.optString("uri")}: not starting it again for it")
                return false
            }
            if (!waitUnlessSuperseded(generation, minOf(750L * (attempt + 1), 3_000L))) {
                Log.i(TAG, "play of $trackUri given up for a later one")
                return false
            }
        }
        if (playGeneration.get() != generation) return false
        // Refused throughout: its Connect device is no longer what the account
        // knows (a broken queue, a lost registration). A new run registers it
        // again, and the player sends its queue once it is back; see [restarted].
        // Once: a run started a moment ago is still signing in, and starting
        // it again only began the wait anew.
        val now = System.currentTimeMillis()
        if (restarting && now - restartedForPlayAt < RESTART_PATIENCE_MS) {
            Log.w(TAG, "Soloist refused every play: already starting again")
            return false
        }
        Log.w(TAG, "Soloist refused every play: starting it again")
        restartedForPlayAt = now
        restarting = true
        restart(app)
        return false
    }
}
