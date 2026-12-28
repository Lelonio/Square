package android.content

/** Files are plain files on a PC. */
class ContentResolver {
    fun openOutputStream(uri: android.net.Uri): java.io.OutputStream? =
        runCatching { java.io.File(java.net.URI(uri.toString())).outputStream() }.getOrNull()

    fun takePersistableUriPermission(uri: android.net.Uri, flags: Int) = Unit
    fun releasePersistableUriPermission(uri: android.net.Uri, flags: Int) = Unit

    fun openInputStream(uri: android.net.Uri): java.io.InputStream? =
        runCatching { java.io.File(java.net.URI(uri.toString())).inputStream() }.getOrNull()
}

open class ContextWrapper(val baseContext: Context) : Context()
