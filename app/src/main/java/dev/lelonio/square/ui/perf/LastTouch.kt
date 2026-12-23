package dev.lelonio.square.ui.perf

import android.os.SystemClock

/** When the app was last touched, for work that waits until it is left alone. */
object LastTouch {
    @Volatile
    var at = 0L

    /** Returns once nothing has touched the app for [quietMs]. */
    suspend fun awaitQuiet(quietMs: Long) {
        while (true) {
            val left = at + quietMs - SystemClock.uptimeMillis()
            if (left <= 0) return
            kotlinx.coroutines.delay(left)
        }
    }
}
