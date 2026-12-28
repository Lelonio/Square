package dev.lelonio.square.widget

/** Home screen widgets have no counterpart here. */
object SquareWidget {
    data class NowPlaying(val title: String, val artist: String, val artworkUri: String?, val playing: Boolean)

    fun publish(context: android.content.Context, now: NowPlaying) = Unit
    fun refresh(context: android.content.Context) = Unit
}
