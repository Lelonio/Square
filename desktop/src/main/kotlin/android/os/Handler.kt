package android.os

import javax.swing.SwingUtilities
import javax.swing.Timer

class Looper private constructor() {
    companion object {
        private val main = Looper()
        @JvmStatic fun getMainLooper(): Looper = main
        @JvmStatic fun myLooper(): Looper? = if (SwingUtilities.isEventDispatchThread()) main else null
    }
}

/** Posts to the window's own thread. */
class Handler(@Suppress("UNUSED_PARAMETER") looper: Looper) {
    private val pending = java.util.concurrent.ConcurrentHashMap<Runnable, Timer>()

    fun post(work: Runnable): Boolean {
        SwingUtilities.invokeLater(work)
        return true
    }

    fun postDelayed(work: Runnable, delayMillis: Long): Boolean {
        val timer = Timer(delayMillis.toInt()) {
            pending.remove(work)
            work.run()
        }
        timer.isRepeats = false
        pending.put(work, timer)?.stop()
        timer.start()
        return true
    }

    fun removeCallbacks(work: Runnable) {
        pending.remove(work)?.stop()
    }
}
