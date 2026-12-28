package coil

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import coil.decode.DataSource
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.ImageResult
import coil.request.SuccessResult
import coil.size.pxOrElse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.security.MessageDigest

/** Pictures from the web or this computer, kept decoded in memory and as files on disk. */
class ImageLoader internal constructor(private val cache: File) {
    class Builder(private val context: Context) {
        fun okHttpClient(client: () -> Any) = this
        fun components(add: ComponentRegistry.() -> Unit) = this
        fun memoryCache(build: () -> coil.memory.MemoryCache) = this
        fun diskCache(build: () -> coil.disk.DiskCache) = this
        fun allowRgb565(allow: Boolean) = this
        fun allowHardware(allow: Boolean) = this
        fun respectCacheHeaders(respect: Boolean) = this
        fun build(): ImageLoader = context.imageLoader
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val memory = object : LinkedHashMap<ImageRequest, Bitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<ImageRequest, Bitmap>) = size > 200
    }

    /** The picture if it is already decoded, for drawing it in the first frame. */
    fun inMemory(request: ImageRequest): Bitmap? = synchronized(memory) { memory[request] }

    suspend fun execute(request: ImageRequest): ImageResult = withContext(Dispatchers.IO) {
        inMemory(request)?.let {
            return@withContext SuccessResult(BitmapDrawable(it), request, DataSource.MEMORY_CACHE)
        }
        runCatching {
            val (bytes, source) = read(request)
            var bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)) { "Not a picture" }
            val wanted = request.size.width.pxOrElse { 0 }
            if (wanted in 1 until bitmap.width) {
                val height = (bitmap.height.toLong() * wanted / bitmap.width).toInt().coerceAtLeast(1)
                bitmap = Bitmap.createScaledBitmap(bitmap, wanted, height, true)
            }
            request.transformations.forEach { bitmap = it.transform(bitmap, request.size) }
            synchronized(memory) { memory[request] = bitmap }
            SuccessResult(BitmapDrawable(bitmap), request, source)
        }.getOrElse { ErrorResult(null, request, it) }
    }

    fun enqueue(request: ImageRequest) {
        scope.launch { execute(request) }
    }

    private fun read(request: ImageRequest): Pair<ByteArray, DataSource> {
        val data = requireNotNull(request.data) { "Nothing to load" }
        if (data is ByteArray) return data to DataSource.MEMORY
        if (data is File) return data.readBytes() to DataSource.DISK
        val address = data.toString()
        if (!address.startsWith("http")) {
            val file = if (address.startsWith("file:")) File(URI(address)) else File(address)
            return file.readBytes() to DataSource.DISK
        }
        val name = MessageDigest.getInstance("SHA-1").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }
        val kept = File(cache, name)
        if (kept.length() > 0) return kept.readBytes() to DataSource.DISK
        check(request.network) { "Not on this computer" }
        val bytes = URI(address).toURL().openStream().use { it.readBytes() }
        kept.writeBytes(bytes)
        return bytes to DataSource.NETWORK
    }
}

interface ImageLoaderFactory {
    fun newImageLoader(): ImageLoader
}

private var shared: ImageLoader? = null

val Context.imageLoader: ImageLoader
    get() = shared ?: ImageLoader(File(cacheDir, "covers").apply { mkdirs() }).also { shared = it }
