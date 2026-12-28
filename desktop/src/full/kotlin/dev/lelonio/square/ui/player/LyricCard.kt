package dev.lelonio.square.ui.player

/** Shares a lyric line as text; the phone app draws it as a picture. */
object LyricCard {
    suspend fun share(
        context: android.content.Context,
        line: String,
        title: String,
        artist: String,
        artworkUrl: String?,
        accent: Int,
    ) {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_SEND)
                .putExtra(android.content.Intent.EXTRA_TEXT, "“$line”\n$title — $artist"),
        )
    }
}
