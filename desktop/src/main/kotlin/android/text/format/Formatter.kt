package android.text.format

object Formatter {
    @Suppress("UNUSED_PARAMETER")
    @JvmStatic
    fun formatShortFileSize(context: android.content.Context, bytes: Long): String {
        var value = bytes.toDouble()
        val units = listOf("B", "kB", "MB", "GB", "TB")
        var unit = 0
        while (value >= 900 && unit < units.lastIndex) {
            value /= 1000
            unit++
        }
        return (if (value < 100 && unit > 0) "%.1f %s" else "%.0f %s").format(value, units[unit])
    }
}
