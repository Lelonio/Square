package android.provider

object DocumentsContract {
    fun getTreeDocumentId(uri: android.net.Uri): String = uri.lastPathSegment.orEmpty()
}
