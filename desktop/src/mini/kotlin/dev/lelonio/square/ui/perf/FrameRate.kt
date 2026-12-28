package dev.lelonio.square.ui.perf

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

/** The phone's frame rate and cost switches, left as they are for a fast device. */
object FrameRate {
    const val diag = ""
    const val glassLite = false
    const val liteEnabled = false
    const val freezeAll = false
    const val pageTravel = false
    const val travelScale = 1f
    const val pagePictures = false
    var stills by mutableIntStateOf(0)
    var stillsGeneration by mutableIntStateOf(0)
}

@androidx.compose.runtime.Composable
@Suppress("UNUSED_PARAMETER")
fun FreezeBackdrop(
    backdrop: dev.lelonio.square.ui.glass.backdrop.backdrops.LayerBackdrop,
    key: Any?,
    progress: () -> Float,
    name: String = "",
) = Unit
