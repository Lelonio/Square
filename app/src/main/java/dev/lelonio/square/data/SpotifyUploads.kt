package dev.lelonio.square.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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

    /** The uploaded files, as songs; null when they could not be read. */
    suspend fun tracks(): List<CatalogTrack>? {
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
        _running.value++
        try {
            return one.withLock {
                withContext(Dispatchers.IO) {
                    runCatching { send(context, client, source, track) }.getOrElse {
                        if (it is kotlinx.coroutines.CancellationException) throw it
                        android.util.Log.w(TAG, "upload failed: ${it.message}")
                        Outcome.Failed(it.message.orEmpty())
                    }
                }
            }
        } finally {
            _running.value--
        }
    }

    private suspend fun send(context: Context, client: okhttp3.OkHttpClient, source: Uri, track: CatalogTrack): Outcome {
        val local = LocalLibrary.spotifyUri(track)
        // Known for certain only from the list itself.
        val there = checkNotNull(tracks()) { "the uploaded files could not be read" }
        if (there.any { ImportedFiles.fileOf(it, listOf(track)) != null }) return Outcome.AlreadyThere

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
        put(context, client, entry.getString("url"), source, mime, size)
        ImportedFiles.learn(mapOf(uri to local), all = false)

        val until = System.currentTimeMillis() + READY_WITHIN_MS
        while (System.currentTimeMillis() < until) {
            val said = runCatching { JSONObject(NativeBridge.uploadReadiness(entry.getString("id"))) }.getOrNull()
            when (val ready = said?.optString("readiness")) {
                "READY" -> return Outcome.Done(uri)
                null, "", "PROCESSING" -> Unit
                else -> if (ready.contains("FAIL") || ready.contains("NOT_FOUND")) {
                    ImportedFiles.forget(uri)
                    return Outcome.Failed(said.toString())
                }
            }
            delay(READY_EVERY_MS)
        }
        return Outcome.Pending(uri)
    }

    /** The bytes, to the address the entry was answered with: signed, and wanting nothing of the account. */
    private fun put(context: Context, client: okhttp3.OkHttpClient, url: String, source: Uri, mime: String, size: Long) {
        val body = object : okhttp3.RequestBody() {
            override fun contentType() = mime.toMediaTypeOrNull()
            override fun contentLength() = size
            override fun writeTo(sink: okio.BufferedSink) {
                context.contentResolver.openInputStream(source)!!.use { it.copyTo(sink.outputStream()) }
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
    private const val READY_WITHIN_MS = 5 * 60_000L
    private const val READY_EVERY_MS = 2_500L
}
