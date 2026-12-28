package dev.lelonio.square.download

import java.io.File

/** YouTube Music is not part of the Windows build. */
object YouTubeDownloads {
    fun init(filesDir: File) = Unit
    fun forget(context: android.content.Context, trackUri: String) = Unit
    fun keptIds(): Set<String> = emptySet()
    fun stop(trackUri: String) = Unit
}
