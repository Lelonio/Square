package android.os

object Trace {
    @JvmStatic
    fun isEnabled() = false
    @JvmStatic
    fun beginSection(name: String) = Unit
    @JvmStatic
    fun endSection() = Unit
}
