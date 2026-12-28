package coil.compose

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult

class AsyncImagePainter {
    sealed interface State {
        data object Empty : State
        data object Loading : State
        class Success(val result: SuccessResult) : State
        class Error(val result: ErrorResult) : State
    }
}

@Composable
fun AsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    onState: ((AsyncImagePainter.State) -> Unit)? = null,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    alpha: Float = 1f,
    colorFilter: ColorFilter? = null,
) {
    val context = LocalContext.current
    val request = model as? ImageRequest ?: ImageRequest(model)
    var bitmap by remember(request) { mutableStateOf(context.imageLoader.inMemory(request)) }
    LaunchedEffect(request) {
        onState?.invoke(AsyncImagePainter.State.Loading)
        when (val result = context.imageLoader.execute(request)) {
            is SuccessResult -> {
                bitmap = (result.drawable as android.graphics.drawable.BitmapDrawable).bitmap
                onState?.invoke(AsyncImagePainter.State.Success(result))
            }
            is ErrorResult -> onState?.invoke(AsyncImagePainter.State.Error(result))
        }
    }
    val shown = bitmap
    if (shown == null) {
        Box(modifier)
    } else {
        Image(
            remember(shown) { shown.asImageBitmap() },
            contentDescription, modifier, alignment, contentScale, alpha, colorFilter,
        )
    }
}
