package coil.memory

class MemoryCache {
    class Builder(context: android.content.Context) {
        fun maxSizePercent(percent: Double) = this
        fun build() = MemoryCache()
    }
}
