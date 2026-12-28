package dev.lelonio.square.backend.youtube

import androidx.compose.runtime.Composable
import androidx.media3.common.Player
import dev.lelonio.square.backend.PlaybackHost
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// YouTube Music's playing and signing in are not part of the Windows build.

object YouTubeVideoMode {
    enum class Unavailable { AGE_RESTRICTED, OTHER }

    val enabled: StateFlow<Boolean> = MutableStateFlow(false)
    val pictureInPicture: StateFlow<Boolean> = MutableStateFlow(false)
    val unavailable: StateFlow<Map<String, Unavailable>> = MutableStateFlow(emptyMap())

    fun setPictureInPicture(active: Boolean) = Unit
    fun reset() = Unit
    fun toggle(player: Player) = Unit
}

object YouTubePlayerFactory {
    fun create(host: PlaybackHost): Player = throw UnsupportedOperationException("YouTube Music is not on Windows")
}

object PlayerChallenges {
    class Script(val id: String, val code: String, val signatureTimestamp: Int)

    fun reset() = Unit
    fun script(context: android.content.Context): Script =
        throw UnsupportedOperationException("YouTube Music is not on Windows")

    fun solve(
        context: android.content.Context,
        script: Script,
        n: List<String>,
        sig: List<String>,
    ): Pair<Map<String, String>, Map<String, String>> = emptyMap<String, String>() to emptyMap()
}

@Composable
fun YouTubeLoginScreen(account: YouTubeAccount, onDone: () -> Unit) = onDone()
