package dev.lelonio.square.ui.perf

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import dev.lelonio.square.ui.glass.backdrop.backdrops.LayerBackdrop
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * While the player travels, the panes that hold their capture of [backdrop]
 * look at a picture of it instead of the backdrop itself, on a mid-range phone.
 *
 * Held glass replays its backdrop's layer by reference: whatever changes in
 * the backdrop has the renderer make every pane's blur and lens again, on
 * every frame, whether the pane holds or not. While the player travels the
 * picture behind its panes grows and fades on every frame, and so each pane
 * was made again on every frame of the opening, most of the GPU's time. A
 * picture does not change under them: the renderer keeps each pane's
 * finished effect and draws it again as it is.
 *
 * The picture is the backdrop as it is with the player open: taken once the
 * player has come to rest, and again as it starts to shut, and kept for the
 * next opening while [key] (the song) is the same. The panes then show on the
 * way what they will show at the end, and going back to the live backdrop
 * there changes nothing on screen. Pictures taken again along the way showed
 * as the glass changing in steps. For a song the player has not stood open
 * on, the picture is taken as the opening starts.
 */
@Composable
fun FreezeBackdrop(backdrop: LayerBackdrop, key: Any?, progress: () -> Float, name: String = "") {
    if (!DeviceTier.midRange) return
    // Nothing to spare where every pane reads the one picture: there is no
    // effect of its own to be made again, and reading the page back costs.
    if (dev.lelonio.square.ui.glass.backdrop.SharedCaptures.availableTo(androidx.compose.ui.platform.LocalView.current)) return
    val currentKey = rememberUpdatedState(key)
    val kept = remember(backdrop) { arrayOfNulls<Any?>(2) } // [picture, its key]
    suspend fun take(): ImageBitmap? {
        val layer = backdrop.graphicsLayer
        if (layer.isReleased || layer.size.width <= 0 || layer.size.height <= 0) return null
        return runCatching { layer.toImageBitmap() }.getOrNull()
    }
    LaunchedEffect(backdrop) {
        try {
            snapshotFlow {
                val p = progress()
                when {
                    !FrameRate.cacheLayers -> 0
                    FrameRate.diag == "nofz$name" -> 0
                    p > 0.001f && p < 0.985f -> 1 // on the way
                    p >= 0.985f -> 2 // open
                    else -> 0 // shut
                }
            }.collectLatest { state ->
                fun show(picture: ImageBitmap?) {
                    val had = backdrop.snapshot != null
                    backdrop.snapshot = picture
                    if (had != (picture != null)) FrameRate.stills += if (picture != null) 1 else -1
                    FrameRate.stillsGeneration++
                }
                when (state) {
                    0 -> show(null)
                    2 -> {
                        show(null)
                        // Once what comes on at the end has settled.
                        delay(SETTLE_MS)
                        take()?.let { kept[0] = it; kept[1] = currentKey.value }
                        if (FrameRate.diag == "stillrest") {
                            show(kept[0] as ImageBitmap?)
                            android.util.Log.i("SquareFreeze", "stillrest $name shown")
                        }
                    }
                    1 -> {
                        val shutting = progress() > 0.5f
                        val ready = kept[0] as ImageBitmap?
                        if (!shutting && ready != null && kept[1] == currentKey.value) {
                            show(ready)
                        } else {
                            // Shutting: what is on screen is the open player.
                            val picture = take() ?: return@collectLatest
                            if (shutting) { kept[0] = picture; kept[1] = currentKey.value }
                            show(picture)
                        }
                    }
                }
            }
        } finally {
            if (backdrop.snapshot != null) {
                backdrop.snapshot = null
                FrameRate.stills--
                FrameRate.stillsGeneration++
            }
        }
    }
}

/** How long after the player comes to rest its picture is taken. */
private const val SETTLE_MS = 900L
