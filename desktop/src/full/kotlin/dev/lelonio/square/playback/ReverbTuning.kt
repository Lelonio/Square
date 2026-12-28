package dev.lelonio.square.playback

/** The room effect is Android's; Windows plays the music dry for now. */
object ReverbTuning {
    fun sendLevel(amount: Float): Float {
        val level = amount.coerceIn(0f, 1f)
        return level * level * 0.85f + level * 0.15f
    }
}
