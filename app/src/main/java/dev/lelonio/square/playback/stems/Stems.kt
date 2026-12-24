package dev.lelonio.square.playback.stems

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * The vocal separation models: the one chosen fetched once, when the karaoke
 * or the a cappella is first wanted, and kept in the app's files. Published
 * with Square's releases and kept out of the APK, which every listener
 * downloads whether they sing along or not.
 */
object Stems {
    private const val TAG = "SquareStems"
    private const val RELEASE = "https://github.com/Lelonio/Square/releases/download/stems-1/"

    /** The models to choose from, in the settings. */
    enum class Choice(
        val fileName: String,
        val size: Long,
        val sha256: String,
    ) {
        /**
         * KUIELab's MDX-Net vocals model ("kuielab_a_vocals", MIT), converted
         * for LiteRT's GPU: its transposed convolutions rewritten as
         * convolutions and depth-to-space (the same arithmetic, which the GPU
         * runs), the time axis fixed at a block, the weights in half
         * precision, and cut into the pieces [VocalModel] runs one at a time.
         * About 15 MB. The better separation; needs a GPU that can carry it.
         */
        QUALITY(
            "kuielab_a_vocals_96_parts.bin",
            14_905_600L,
            "85cd4ad914b4ae065177a87c2225c49c6b5d7b634e8060cb95ceb653bf9c8ab9",
        ),

        /**
         * Deezer's Spleeter, two stems (MIT), from sherpa-onnx's export,
         * converted for LiteRT with the time axis fixed at a block and the
         * weights in half precision. About 39 MB. On the processor, light
         * enough for any phone; some of the band stays in the voice.
         */
        LIGHT(
            "spleeter_2stems_128.bin",
            39_339_964L,
            "170273945af2a6398717797e0ca900e95875ccf3ae0b874816e67038632eb0c3",
        ),
    }

    enum class State { ABSENT, DOWNLOADING, LOADING, READY, FAILED }

    private val _state = kotlinx.coroutines.flow.MutableStateFlow(State.ABSENT)
    val state: kotlinx.coroutines.flow.StateFlow<State> = _state

    private val _progress = kotlinx.coroutines.flow.MutableStateFlow(0f)
    /** How much of the model is downloaded, 0 to 1. */
    val progress: kotlinx.coroutines.flow.StateFlow<Float> = _progress

    private val _choice = kotlinx.coroutines.flow.MutableStateFlow(Choice.QUALITY)
    val choice: kotlinx.coroutines.flow.StateFlow<Choice> = _choice

    @Volatile private var appContext: Context? = null
    /** The model loaded, and which it is. */
    @Volatile private var loaded: Pair<Choice, VocalNet>? = null
    private val lock = Object()
    /** One thread fetches and loads, whatever is chosen meanwhile; see [want]. */
    private var working = false

    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val saved = prefs(app).getString(KEY_CHOICE, null)
        _choice.value = Choice.entries.firstOrNull { it.name == saved } ?: Choice.QUALITY
        // Not loaded here: seconds of processor and the GPU, on every start,
        // for an effect most starts never use. See [ready] and [want].
    }

    /**
     * The controls are on screen: a model already downloaded is loaded now, so
     * it is there when they are moved. Nothing is downloaded for looking.
     */
    fun ready() {
        val context = appContext ?: return
        if (file(context, _choice.value).length() == _choice.value.size) want()
    }

    private fun prefs(context: Context) = context.getSharedPreferences("stems", Context.MODE_PRIVATE)

    /** Another model chosen: the one in use let go, this one fetched when next wanted. */
    fun choose(choice: Choice) {
        val context = appContext ?: return
        if (choice == _choice.value) return
        prefs(context).edit().putString(KEY_CHOICE, choice.name).apply()
        _choice.value = choice
        val old = synchronized(lock) { loaded.also { loaded = null } }
        _state.value = State.ABSENT
        // Closed once whatever was separating with it has noticed and let go.
        old?.let { (_, net) ->
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ net.close() }, 10_000L)
        }
        want()
    }

    private fun file(context: Context, choice: Choice) = File(File(context.filesDir, "stems"), choice.fileName)

    /** Asked for: downloaded if need be, then loaded, off the caller's thread. */
    fun want() {
        val context = appContext ?: return
        synchronized(lock) {
            if (working || loaded?.first == _choice.value) return
            working = true
        }
        Thread({
            while (true) {
                val choice = _choice.value
                load(context, choice)
                // Another chosen while this one was on its way: that one now.
                synchronized(lock) {
                    if (_choice.value == choice) {
                        working = false
                        return@Thread
                    }
                }
            }
        }, "stems-load").start()
    }

    /** Fetches and opens [choice], and gives up as soon as it is no longer the one chosen. */
    private fun load(context: Context, choice: Choice) {
        try {
            // Earlier formats.
            File(context.filesDir, "stems/kuielab_a_vocals.onnx").delete()
            File(context.filesDir, "stems/kuielab_a_vocals_96.tflite").delete()
            File(context.filesDir, "stems/parts").deleteRecursively()
            val target = file(context, choice)
            if (target.length() != choice.size) download(target, choice)
            stillChosen(choice)
            _state.value = State.LOADING
            val parts = File(target.parentFile, choice.name.lowercase())
            // Unpacked again whenever they are not from this download.
            val unpacked = File(parts, "from")
            if (!unpacked.exists() || unpacked.readText() != choice.sha256) {
                parts.deleteRecursively()
                VocalModel.unpack(target, parts)
                unpacked.writeText(choice.sha256)
            }
            val net: VocalNet = when (choice) {
                Choice.QUALITY -> MdxNet(VocalModel.open(parts))
                Choice.LIGHT -> SpleeterNet.open(parts)
            }
            synchronized(lock) {
                if (_choice.value == choice) {
                    loaded = choice to net
                    _state.value = State.READY
                } else {
                    net.close()
                }
            }
            android.util.Log.i(TAG, "model ready: $choice")
        } catch (e: Throwable) {
            android.util.Log.w(TAG, "model unavailable: $choice, $e")
            if (_choice.value == choice) _state.value = State.FAILED
        }
    }

    private fun stillChosen(choice: Choice) = check(_choice.value == choice) { "another model was chosen" }

    private fun download(target: File, choice: Choice) {
        _state.value = State.DOWNLOADING
        _progress.value = 0f
        android.util.Log.i(TAG, "downloading $choice")
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        val client = okhttp3.OkHttpClient()
        client.newCall(okhttp3.Request.Builder().url(RELEASE + choice.fileName).build()).execute().use { response ->
            check(response.isSuccessful) { "download failed: ${response.code}" }
            val digest = MessageDigest.getInstance("SHA-256")
            response.body!!.byteStream().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var got = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        stillChosen(choice)
                        got += n
                        _progress.value = (got.toFloat() / choice.size).coerceAtMost(1f)
                        digest.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                    }
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (hash != choice.sha256 || part.length() != choice.size) {
                part.delete()
                error("the model downloaded is not the one expected")
            }
        }
        check(part.renameTo(target)) { "could not keep the model" }
        // The other model's download is not kept: one is enough room taken.
        Choice.entries.filter { it != choice && it != _choice.value }.forEach { other ->
            File(target.parentFile, other.fileName).delete()
            File(target.parentFile, other.name.lowercase()).deleteRecursively()
        }
    }

    /** The model in use, or null while it is not ready. */
    internal fun current(): VocalNet? = loaded?.second

    /** A separator for one output, or null while the model is not ready. */
    internal fun separator(): StemSeparator? = current()?.let { StemSeparator(it) }

    private const val KEY_CHOICE = "model"
}
