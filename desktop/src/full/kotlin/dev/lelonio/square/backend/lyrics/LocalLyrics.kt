package dev.lelonio.square.backend.lyrics

import dev.lelonio.square.data.Lyrics

/** Lyrics kept beside the phone's own music files, which Windows does not read yet. */
object LocalLyrics {
    val folder = kotlinx.coroutines.flow.MutableStateFlow<android.net.Uri?>(null)

    fun attach(context: android.content.Context) = Unit
    fun handles(uri: String): Boolean = dev.lelonio.square.data.LocalLibrary.isLocal(uri)
    suspend fun lyrics(uri: String): Lyrics? = null
}
