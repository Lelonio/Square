package dev.lelonio.square.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import dev.lelonio.square.R
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A file of this phone's put into the listener's Spotify library, as Spotify's
 * "Import to Your Library" does: from there it plays on every device of
 * theirs, with no file. What is sent, and in what order, is written down in
 * docs/playback-core.md.
 */
object SpotifyUploads {

    /** The list Spotify keeps of them. */
    const val LIST = "spotify:playlist:37i9dQZEVXhds8kU6ckEgw"

    sealed interface Outcome {
        data class Done(val uri: String) : Outcome
        /** Sent, and still being made ready by Spotify when this stopped asking. */
        data class Pending(val uri: String) : Outcome
        data object AlreadyThere : Outcome
        data object NoRoom : Outcome
        data class Failed(val why: String) : Outcome
    }

    /** One at a time: a second press on the same song would upload it twice. */
    private val one = Mutex()

    private val _running = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** How many files are on their way, or waiting to be. */
    val running: kotlinx.coroutines.flow.StateFlow<Int> = _running

    enum class Stage { PREPARING, SENDING, READYING, OVER }

    /**
     * Where the files being imported have got to, for the bubble and the
     * notification. [title] is of the one on its way, the [at]th of [total];
     * [fraction] is how much of it is sent, while it is.
     */
    data class Progress(
        val title: String,
        val stage: Stage,
        val fraction: Float = 0f,
        val at: Int = 1,
        val total: Int = 1,
        val failed: Int = 0,
        val outcome: Outcome? = null,
    ) {
        val over: Boolean get() = stage == Stage.OVER

        /** How much of the file is sent; null while there is no telling how long is left. */
        val sent: Float? get() = if (stage == Stage.SENDING) fraction else null

        fun says(context: Context): String {
            fun text(id: Int, vararg with: Any) = context.getString(id, *with)
            if (over) {
                if (total > 1) return text(R.string.upload_batch_over, total - failed, failed)
                return when (outcome) {
                    is Outcome.Pending -> text(R.string.upload_over_pending)
                    Outcome.AlreadyThere -> text(R.string.upload_over_already)
                    Outcome.NoRoom -> text(R.string.upload_no_room)
                    is Outcome.Failed -> text(R.string.upload_over_failed)
                    else -> text(R.string.upload_over_done)
                }
            }
            val doing = when (stage) {
                Stage.PREPARING -> text(R.string.upload_stage_prepare)
                Stage.SENDING -> text(R.string.upload_stage_send, (fraction * 100).toInt())
                else -> text(R.string.upload_stage_ready)
            }
            return if (total > 1) text(R.string.upload_count, at, total) + " · " + doing else doing
        }
    }

    private val _progress = kotlinx.coroutines.flow.MutableStateFlow<Progress?>(null)

    /** The import under way, and for a few seconds how it went; null otherwise. */
    val progress: kotlinx.coroutines.flow.StateFlow<Progress?> = _progress

    /** Files asked for, finished and failed since there was last nothing to do. */
    private var asked = 0
    private var finished = 0
    private var failed = 0
    private val counts = Any()
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Default)

    private fun show(title: String, stage: Stage, fraction: Float = 0f) = synchronized(counts) {
        _progress.value = Progress(title, stage, fraction, finished + 1, asked, failed)
    }

    /** One more to send, said at once: the first, and how many, are on screen before anything is read. */
    private fun begin(context: Context, title: String) {
        val first = synchronized(counts) {
            if (_running.value == 0) {
                asked = 0
                finished = 0
                failed = 0
            }
            _running.value++
            asked++
            _progress.value = _progress.value?.takeIf { !it.over }?.copy(total = asked) ?: Progress(title, Stage.PREPARING)
            _running.value == 1
        }
        if (first) UploadService.start(context)
    }

    private fun end(title: String, outcome: Outcome?) {
        val last = synchronized(counts) {
            finished++
            if (outcome !is Outcome.Done && outcome !is Outcome.Pending && outcome != Outcome.AlreadyThere) failed++
            _running.value--
            if (_running.value > 0) return
            Progress(title, Stage.OVER, at = finished, total = asked, failed = failed, outcome = outcome).also { _progress.value = it }
        }
        scope.launch {
            delay(OVER_FOR_MS)
            _progress.compareAndSet(last, null)
        }
    }

    /** The uploaded files, as songs; null when they could not be read. */
    suspend fun tracks(): List<CatalogTrack>? = entries()?.filterNot { ImportedFiles.isEmpty(it.uri) }

    /** The same with the entries nothing was sent for; see [ImportedFiles.sending]. */
    private suspend fun entries(): List<CatalogTrack>? {
        refresh()
        return Catalog.playlistWhole(LIST)
    }

    /** What may be uploaded and what is left of it, in milliseconds; null when unread. */
    suspend fun room(): Pair<Long, Long>? = withContext(Dispatchers.IO) {
        runCatching {
            JSONObject(NativeBridge.uploadQuota()).let { it.getLong("quota_duration_ms") to it.getLong("remaining_duration_ms") }
        }.getOrNull()
    }

    /** The uploaded files read again, with the names each had; null when unread. */
    suspend fun refresh(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val list = JSONArray(NativeBridge.uploads())
            ImportedFiles.learn(
                (0 until list.length()).associate { index ->
                    val file = list.getJSONObject(index)
                    file.getString("uri") to file.optString("localUri").takeIf { it.startsWith(LocalLibrary.SPOTIFY_PREFIX) }
                },
            )
        }.onFailure { android.util.Log.w(TAG, "uploaded files not read: ${it.message}") }.isSuccess
    }

    /** The file at [source], which [track] describes; see [LocalLibrary.tagged]. */
    suspend fun upload(context: Context, client: okhttp3.OkHttpClient, source: Uri, track: CatalogTrack): Outcome {
        begin(context, track.name)
        var outcome: Outcome? = null
        try {
            return one.withLock {
                withContext(Dispatchers.IO) {
                    runCatching { send(context, client, source, track) }.getOrElse {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        android.util.Log.w(TAG, "upload failed: ${it.message}")
                        Outcome.Failed(it.message.orEmpty())
                    }
                }
            }.also { outcome = it }
        } finally {
            end(track.name, outcome)
        }
    }

    private suspend fun send(context: Context, client: okhttp3.OkHttpClient, source: Uri, track: CatalogTrack): Outcome {
        show(track.name, Stage.PREPARING)
        val local = LocalLibrary.spotifyUri(track)
        // Known for certain only from the list itself.
        val there = checkNotNull(entries()) { "the uploaded files could not be read" }
            .filter { ImportedFiles.fileOf(it, listOf(track)) != null }
        // One whose sending broke off may have got there all the same: with
        // the connection lost only after its last byte.
        val arrived = there.filter {
            !ImportedFiles.isEmpty(it.uri) || readiness(it.uri.substringAfterLast(':'))?.optString("readiness") == "READY"
        }
        arrived.forEach { ImportedFiles.sent(it.uri) }
        if (arrived.isNotEmpty()) return Outcome.AlreadyThere

        val quota = JSONObject(NativeBridge.uploadQuota())
        if (quota.optLong("remaining_file_count", 1) < 1 ||
            quota.optLong("remaining_duration_ms", Long.MAX_VALUE) < track.durationMs
        ) return Outcome.NoRoom

        val size = context.contentResolver.openAssetFileDescriptor(source, "r")!!.use { it.length }
        check(size > 0) { "the file's size is not known" }
        val mime = context.contentResolver.getType(source)?.takeIf { it.startsWith("audio/") } ?: "audio/mpeg"

        // Before the entry, so that nothing is left half made for want of a file.
        val cover = runCatching { cover(context, source, track.artworkUrl) }
            .onFailure { android.util.Log.i(TAG, "uploading with no cover: ${it.message}") }
            .getOrNull()
        val entry = JSONObject(
            NativeBridge.uploadCreate(
                JSONObject()
                    .put("title", track.name)
                    .put("artist", track.artist)
                    .put("album", track.album)
                    .put("durationMs", track.durationMs)
                    .put("cover", cover.orEmpty())
                    .toString(),
            ),
        )
        val uri = entry.getString("uri")
        android.util.Log.i(TAG, "uploading $size bytes of $mime as $uri, cover=${cover != null}")
        show(track.name, Stage.SENDING)
        ImportedFiles.sending(uri)
        put(context, client, entry.getString("url"), source, mime, size) { show(track.name, Stage.SENDING, it) }
        ImportedFiles.sent(uri)
        ImportedFiles.learn(mapOf(uri to local), all = false)
        show(track.name, Stage.READYING)

        val until = System.currentTimeMillis() + READY_WITHIN_MS
        while (System.currentTimeMillis() < until) {
            val said = readiness(entry.getString("id"))
            when (val ready = said?.optString("readiness")) {
                "READY" -> return Outcome.Done(uri)
                null, "", "PROCESSING" -> Unit
                else -> if (ready.contains("FAIL") || ready.contains("NOT_FOUND")) {
                    ImportedFiles.forget(uri)
                    ImportedFiles.sending(uri)
                    return Outcome.Failed(said.toString())
                }
            }
            delay(READY_EVERY_MS)
        }
        return Outcome.Pending(uri)
    }

    /** How far Spotify is with the entry [id]; null when it did not say. */
    private fun readiness(id: String): JSONObject? =
        runCatching { JSONObject(NativeBridge.uploadReadiness(id)) }.getOrNull()

    /** The bytes, to the address the entry was answered with: signed, and wanting nothing of the account. */
    private fun put(
        context: Context,
        client: okhttp3.OkHttpClient,
        url: String,
        source: Uri,
        mime: String,
        size: Long,
        /** How much is sent, 0 to 1, a hundredth at a time. */
        sent: (Float) -> Unit,
    ) {
        val body = object : okhttp3.RequestBody() {
            override fun contentType() = mime.toMediaTypeOrNull()
            override fun contentLength() = size
            override fun writeTo(sink: okio.BufferedSink) {
                var said = 0
                var done = 0L
                val piece = ByteArray(32 * 1024)
                context.contentResolver.openInputStream(source)!!.use { input ->
                    while (true) {
                        val read = input.read(piece)
                        if (read < 0) break
                        sink.write(piece, 0, read)
                        // Out as it goes, or it is only counted into a buffer.
                        sink.flush()
                        done += read
                        val percent = (done * 100 / size).toInt().coerceAtMost(100)
                        if (percent != said) {
                            said = percent
                            sent(percent / 100f)
                        }
                    }
                }
            }
        }
        val patient = client.newBuilder()
            .writeTimeout(2, java.util.concurrent.TimeUnit.MINUTES)
            .readTimeout(2, java.util.concurrent.TimeUnit.MINUTES)
            .callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()
        patient.newCall(okhttp3.Request.Builder().url(url).put(body).build()).execute().use { answer ->
            // The address is a key to the upload: not for the log.
            check(answer.isSuccessful) { "the file was answered ${answer.code}" }
        }
    }

    /** The picture in the file, or its album's, uploaded; its id. Null when it has none. */
    private fun cover(context: Context, source: Uri, album: String?): String? {
        val inside = runCatching {
            val reader = android.media.MediaMetadataRetriever()
            try {
                reader.setDataSource(context, source)
                reader.embeddedPicture
            } finally {
                reader.release()
            }
        }.getOrNull()
        val picture = inside ?: album?.let { address ->
            runCatching { context.contentResolver.openInputStream(Uri.parse(address))?.use { it.readBytes() } }.getOrNull()
        } ?: return null
        val whole = BitmapFactory.decodeByteArray(picture, 0, picture.size) ?: return null
        val scale = COVER_SIDE.toFloat() / maxOf(whole.width, whole.height)
        val bitmap = if (scale >= 1f) whole else Bitmap.createScaledBitmap(
            whole, (whole.width * scale).toInt().coerceAtLeast(1), (whole.height * scale).toInt().coerceAtLeast(1), true,
        )
        val file = File.createTempFile("upload", ".jpg", context.cacheDir)
        return try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            NativeBridge.uploadCover(file.path, "image/jpeg")
        } finally {
            file.delete()
        }
    }

    private const val TAG = "SpotifyUploads"
    private const val COVER_SIDE = 1_000

    /** How long the bubble stays to say how it went. */
    private const val OVER_FOR_MS = 4_000L
    private const val READY_WITHIN_MS = 5 * 60_000L
    private const val READY_EVERY_MS = 2_500L
}
