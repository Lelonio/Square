package android.os

object SystemClock {
    private val start = System.nanoTime()
    fun elapsedRealtime(): Long = (System.nanoTime() - start) / 1_000_000
    fun uptimeMillis(): Long = elapsedRealtime()
}
