package coil.request

import android.content.Context
import coil.decode.DataSource
import coil.size.Scale
import coil.size.Size
import coil.transform.Transformation

enum class CachePolicy { ENABLED, DISABLED }

/** What to load and how. Equal requests are one request, so a recomposition does not load again. */
data class ImageRequest(
    val data: Any?,
    val size: Size = Size.ORIGINAL,
    val network: Boolean = true,
    val transformations: List<Transformation> = emptyList(),
) {
    class Builder(@Suppress("UNUSED_PARAMETER") context: Context) {
        private var request = ImageRequest(null)

        fun data(data: Any?) = apply { request = request.copy(data = data) }
        fun size(px: Int) = size(px, px)
        fun size(width: Int, height: Int) = apply { request = request.copy(size = Size(width, height)) }
        fun size(size: Size) = apply { request = request.copy(size = size) }
        fun networkCachePolicy(policy: CachePolicy) = apply { request = request.copy(network = policy == CachePolicy.ENABLED) }
        fun diskCachePolicy(policy: CachePolicy) = this
        fun memoryCachePolicy(policy: CachePolicy) = this
        fun scale(scale: Scale) = this
        fun crossfade(on: Boolean) = this
        fun crossfade(millis: Int) = this
        fun allowHardware(on: Boolean) = this
        fun transformations(vararg list: Transformation) = apply { request = request.copy(transformations = list.toList()) }
        fun build() = request
    }
}

sealed interface ImageResult {
    val drawable: android.graphics.drawable.Drawable?
    val request: ImageRequest
}

class SuccessResult(
    override val drawable: android.graphics.drawable.Drawable,
    override val request: ImageRequest,
    val dataSource: DataSource,
) : ImageResult

class ErrorResult(
    override val drawable: android.graphics.drawable.Drawable?,
    override val request: ImageRequest,
    val throwable: Throwable,
) : ImageResult
