package coil.disk

class DiskCache {
    class Builder {
        fun directory(directory: java.io.File) = this
        fun maxSizePercent(percent: Double) = this
        fun build() = DiskCache()
    }
}
