package dev.lelonio.square.data

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The account's uploaded files can be listed here; sending new ones needs a file picker, not on Windows yet. */
object SpotifyUploads {
    const val LIST = "spotify:playlist:37i9dQZEVXhds8kU6ckEgw"

    sealed interface Outcome {
        data class Done(val uri: String) : Outcome
        data class Pending(val uri: String) : Outcome
        data object AlreadyThere : Outcome
        data object NoRoom : Outcome
        data class Failed(val why: String) : Outcome
    }

    enum class Stage { PREPARING, SENDING, READYING, OVER }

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
        val sent: Float? get() = if (stage == Stage.SENDING) fraction else null
        fun says(context: Context): String = title
    }

    val running: StateFlow<Int> = MutableStateFlow(0)
    val progress: StateFlow<Progress?> = MutableStateFlow(null)

    suspend fun tracks(): List<CatalogTrack>? = Catalog.playlistWhole(LIST)
    suspend fun room(): Pair<Long, Long>? = null

    suspend fun upload(context: Context, client: okhttp3.OkHttpClient, source: Uri, track: CatalogTrack): Outcome =
        Outcome.Failed("Uploading is not supported on Windows yet")
}
