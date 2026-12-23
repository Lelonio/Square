package dev.lelonio.square.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Covers for Android Auto, served by the app itself (#137).
 *
 * Every cover used to reach the media session as a web address. Android Auto's
 * full-screen player shows them, from the picture Media3 attaches, but its
 * small card reads only the address and does not load a web one: the card sat
 * blank while the big player had the cover. Android Auto asks for artwork as
 * a `content://` address the app answers itself, which is what this is.
 *
 * Only what the session shares is rewritten (see [CarArtworkPlayer]). The
 * phone's own screens keep loading the web address as before, so they are no
 * slower for it. The playing song's cover is fetched ahead, in the background;
 * any other when the car asks for it, and served from disk after that.
 *
 * Every cover handed out used to be fetched ahead, which is every song of the
 * queue and all the library the session describes, car or no car: hundreds of
 * downloads at every start, more than the folder keeps, so the same ones again
 * at the next, and some forty seconds of a phone's processor just as the app
 * opened.
 */
object CarArtwork {

    @Volatile
    private var app: Context? = null

    /** Web address to the address handed out, so a cover is worked out once. */
    private val cars = ConcurrentHashMap<String, Uri>()

    /** Key to web address, for the provider and for turning an address back. */
    private val webs = ConcurrentHashMap<String, String>()

    /** Keys being fetched now, so two asks for one cover fetch it once. */
    private val locks = ConcurrentHashMap<String, Any>()

    private val fetcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "car-artwork").apply { isDaemon = true }
    }

    fun attach(context: Context) {
        if (app == null) app = context.applicationContext
    }

    private fun authority(context: Context) = "${context.packageName}$AUTHORITY_SUFFIX"

    /**
     * The address Android Auto is given for [uri]: a `content://` one for a
     * web cover, anything else as it is. Cheap after the first time for a
     * cover, since the session asks for the same song's metadata over and over.
     */
    fun toCar(uri: Uri?): Uri? {
        val context = app ?: return uri
        val scheme = uri?.scheme ?: return uri
        if (scheme != "http" && scheme != "https") return uri
        val web = uri.toString()
        cars[web]?.let { return it }
        val key = keyOf(web)
        val car = Uri.Builder()
            .scheme("content")
            .authority(authority(context))
            .appendPath(key)
            .build()
        webs[key] = web
        cars[web] = car
        return car
    }

    /** Fetches [web], the playing song's cover, so the car is answered from disk when it asks. */
    fun ahead(web: Uri?) {
        val text = web?.toString() ?: return
        if (text == lastAhead || (web.scheme != "http" && web.scheme != "https")) return
        lastAhead = text
        toCar(web)
        fetcher.execute { runCatching { fileFor(keyOf(text)) } }
    }

    @Volatile
    private var lastAhead: String? = null

    /** The web address a car address stands for; anything else as it is. */
    fun toWeb(uri: Uri?): Uri? {
        val key = keyIn(uri) ?: return uri
        return webs[key]?.let(Uri::parse) ?: uri
    }

    fun toWeb(text: String?): String? {
        if (text == null || !text.startsWith("content://")) return text
        return toWeb(Uri.parse(text))?.toString()
    }

    private fun keyIn(uri: Uri?): String? {
        val context = app ?: return null
        if (uri?.scheme != "content" || uri.authority != authority(context)) return null
        return uri.lastPathSegment?.takeIf { KEY.matches(it) }
    }

    private fun keyOf(web: String): String =
        MessageDigest.getInstance("SHA-1")
            .digest(web.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private fun directory(context: Context): File =
        File(context.cacheDir, "car-artwork").apply { mkdirs() }

    /**
     * The cover for [key] on disk, fetched first if it is not there yet.
     * Blocking: called on the provider's binder thread or the fetcher's, never
     * on the main thread.
     */
    internal fun fileFor(key: String): File? {
        val context = app ?: return null
        if (!KEY.matches(key)) return null
        val dir = directory(context)
        val file = File(dir, key)
        if (file.length() > 0) return file

        synchronized(locks.getOrPut(key) { Any() }) {
            if (file.length() > 0) return file
            val note = File(dir, "$key.url")
            // After a restart the map is empty, but the car may still hold an
            // address from before: the note beside the cover says what it was.
            val web = webs[key]
                ?: note.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.startsWith("http") }
                ?: return null
            if (!note.exists()) runCatching { note.writeText(web) }

            // Kept with a download: read from there, with no network to ask
            // and none needed. The notification had no picture offline, for
            // songs whose cover was on the phone all along.
            dev.lelonio.square.download.DownloadExtras.fileOf(web, "art")?.takeIf { it.length() > 0 }?.let { return it }

            val client = (context as? dev.lelonio.square.SquareApplication)?.sharedHttpClient
                ?: okhttp3.OkHttpClient()
            val request = okhttp3.Request.Builder().url(web).build()
            val part = File(dir, "$key.part")
            val fetched = runCatching {
                client.newCall(request).execute().use { response ->
                    val body = response.body
                    if (!response.isSuccessful || body == null) return@use false
                    if (body.contentLength() > MAX_BYTES) return@use false
                    part.outputStream().use { out -> body.byteStream().copyTo(out) }
                    part.length() in 1..MAX_BYTES
                }
            }.getOrDefault(false)
            if (!fetched || !part.renameTo(file)) {
                part.delete()
                return null
            }
            prune(dir)
            return file
        }
    }

    /** Keeps the folder to the most recent covers; a car shows one at a time. */
    private fun prune(dir: File) {
        val covers = dir.listFiles { f -> KEY.matches(f.name) } ?: return
        // A few over at a time, not one by one with the whole folder read and
        // put in order for each.
        if (covers.size <= MAX_COVERS + PRUNE_EVERY) return
        covers.map { it to it.lastModified() }.sortedBy { it.second }
            .take(covers.size - MAX_COVERS)
            .forEach { (cover, _) ->
                cover.delete()
                File(dir, "${cover.name}.url").delete()
            }
    }

    const val AUTHORITY_SUFFIX = ".artwork"
    private val KEY = Regex("[0-9a-f]{40}")
    private const val MAX_BYTES = 4L * 1024 * 1024
    private const val MAX_COVERS = 300
    private const val PRUNE_EVERY = 30
}

/**
 * Serves [CarArtwork]'s covers, read-only. Exported because Android Auto is
 * another app; it answers only addresses the app handed out itself, by a key
 * of their web address, so it cannot be used to fetch anything else.
 */
class CarArtworkProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        context?.let(CarArtwork::attach)
        return true
    }

    override fun getType(uri: Uri): String = "image/*"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("covers are read-only")
        val key = uri.lastPathSegment ?: throw FileNotFoundException(uri.toString())
        val file = CarArtwork.fileFor(key) ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
