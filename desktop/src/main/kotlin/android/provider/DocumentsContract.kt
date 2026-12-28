package android.provider

object DocumentsContract {
    @JvmStatic
    fun getTreeDocumentId(uri: android.net.Uri): String = uri.lastPathSegment.orEmpty()
}
