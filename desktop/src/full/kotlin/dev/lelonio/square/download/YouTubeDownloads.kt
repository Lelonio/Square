package dev.lelonio.square.download

import java.io.File

/** YouTube Music is not part of the Windows build. */
object YouTubeDownloads {
    fun init(filesDir: File) = Unit
    fun forget(context: android.content.Context, trackUri: String) = Unit
    fun keptIds(): Set<String> = emptySet()
    fun stop(trackUri: String) = Unit
    suspend fun download(
        context: android.content.Context,
        trackUri: String,
        onProgress: (Float) -> Unit,
    ): dev.lelonio.square.data.DownloadStore.FileRecord = throw java.io.IOException("YouTube downloads are not on Windows")
}
