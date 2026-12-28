package dev.lelonio.square.ui

/** A Spotify link the app was opened with; declared in MainActivity on the phone. */
data class LinkRequest(
    val uri: String,
    val n: Int,
    val name: String = "",
    val artworkUrl: String? = null,
    val fromWidget: Boolean = false,
)
