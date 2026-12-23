package dev.lelonio.square.playback.core

/**
 * Soloist's changes of song, each counted once.
 *
 * It says a change in two messages: one counted by [serial] (the same song
 * again is one too), and its state, which at times comes first and names the
 * new song under the old count. Taken for two, a file was loaded twice.
 */
class Changes {
    private var uri: String? = null
    private var serial = Int.MIN_VALUE
    private var count = 0

    /** The state named the song before its change was counted. */
    private var early = false

    /** Soloist started again and counting from the start, on the song it was on: no change. */
    fun again(uri: String, serial: Int) {
        this.uri = uri
        this.serial = serial
        early = false
    }

    fun of(uri: String, serial: Int): Int {
        when {
            serial != this.serial -> {
                if (!(early && uri == this.uri)) count++
                early = false
            }
            uri != this.uri -> {
                count++
                early = true
            }
        }
        this.uri = uri
        this.serial = serial
        return count
    }
}
