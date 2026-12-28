package android.os

object Trace {
    fun isEnabled() = false
    fun beginSection(name: String) = Unit
    fun endSection() = Unit
}
