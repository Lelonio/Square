package dev.lelonio.square.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.lelonio.square.ui.glass.LiquidSlider
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.sliderSemantics
import dev.lelonio.square.ui.library.formatDuration
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.roundToInt

/** The thumb's size while held, which is the size it is drawn at. */
private val THUMB_HELD = 36.dp

/** The height the bar takes in the column, the touch target's. */
private val BAR_ROOM = 28.dp

/** How near a chorus mark a finger has to be to be taken to it. */
private val SNAP_REACH = 18.dp

/** The chorus marks: how far under the bar's middle, and how big. */
private val MARK_BELOW = 9.dp
private val MARK_RADIUS = 1.8.dp

/** How long the thumb waits at a seek's target for playback to reach it. */
private const val SETTLE_MS = 2_000L

/** Close enough to the target, as a share of the song, to let go of it. */
private const val SETTLE_CLOSE = 0.01f

/**
 * The playback position, as a thin capsule.
 *
 * Not [dev.lelonio.square.ui.glass.LiquidSlider], and not the waveform this
 * replaced. The waveform looked good but invented its shape, and the reference
 * this screen follows uses a plain bar. The library's slider is the wrong tool
 * for a different reason: it reports every intermediate value, and each one here
 * would be a seek — the engine would spend a drag re-buffering instead of
 * playing.
 *
 * So the position is scrubbed locally and committed once, on release. While a
 * drag is in progress the incoming position is ignored, or each update would
 * yank the bar back to where playback still is.
 *
 * Given a [backdrop], it is the liquid slider after all — the same glass thumb
 * as the effects panel — with the seek still made once, when the finger lifts;
 * see LiquidSlider's onValueChangeFinished.
 */
@Composable
fun GlassProgressBar(
    positionMs: State<Long>,
    durationMs: Long,
    onSeek: (Long) -> Unit,
    accentColor: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
    backdrop: Backdrop? = null,
    /**
     * Where the finger is, in milliseconds, while it holds the bar; null once
     * the bar is showing playback again. For the time beside it, which would
     * otherwise say where the song is rather than where it is being taken.
     */
    onScrub: (Long?) -> Unit = {},
    /**
     * Places in the song worth landing on, in milliseconds: where its chorus
     * starts (see Chorus). Drawn as dots under the bar, and a drag let go
     * close to one lands on it.
     */
    marks: List<Long> = emptyList(),
) {
    val fractions = remember(marks, durationMs) {
        if (durationMs <= 0) emptyList()
        else marks.map { it.toFloat() / durationMs }.filter { it in 0f..1f }
    }
    // A finger within SNAP_REACH of a mark is taken to it: a tap on a dot
    // lands on it, and a drag is pulled onto one as it passes, with a tick.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var barWidth by remember { mutableStateOf(0) }
    var heldOn by remember { mutableStateOf<Float?>(null) }
    val snap: (Float) -> Float = { at ->
        val reach = if (barWidth > 0) with(density) { SNAP_REACH.toPx() } / barWidth else 0f
        val near = fractions.minByOrNull { abs(it - at) }?.takeIf { abs(it - at) < reach }
        if (near != null && near != heldOn) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
        }
        heldOn = near
        near ?: at
    }
    val dots = Modifier.onSizeChanged { barWidth = it.width }.drawBehind {
        if (fractions.isEmpty()) return@drawBehind
        val y = size.height / 2f + MARK_BELOW.toPx()
        val radius = MARK_RADIUS.toPx()
        // Where the thumb stands for that value: the slider's track is the
        // whole width.
        for (f in fractions) {
            drawCircle(trackColor.copy(alpha = 0.9f), radius, Offset(size.width * f, y))
        }
    }
    var scrubbing by remember { mutableStateOf<Float?>(null) }
    var width by remember { mutableStateOf(1f) }
    val latestOnScrub by rememberUpdatedState(onScrub)
    LaunchedEffect(scrubbing, durationMs) {
        latestOnScrub(scrubbing?.let { (it * durationMs).toLong() })
    }

    if (dev.lelonio.square.ui.perf.FrameRate.diag == "noslider") {
        androidx.compose.foundation.layout.Spacer(modifier.fillMaxWidth().height(BAR_ROOM))
        return
    }
    // For a screen reader: the time, once a second and not at every frame the
    // position moves in.
    val second by remember(positionMs) { derivedStateOf { positionMs.value / 1000 } }
    val reading = { "${formatDuration(second * 1000)} / ${formatDuration(durationMs)}" }
    val readValue = { progressOf(second * 1000, durationMs) }
    if (backdrop != null) {
        // Where the finger left the thumb, held until playback gets there. Let
        // go straight away and the thumb slid back to the old position, then
        // forward again once the seek landed: a bounce on every scrub.
        var settling by remember { mutableStateOf<Float?>(null) }
        LaunchedEffect(settling) {
            val target = settling ?: return@LaunchedEffect
            withTimeoutOrNull(SETTLE_MS) {
                snapshotFlow { progressOf(positionMs.value, durationMs) }
                    .first { abs(it - target) < SETTLE_CLOSE }
            }
            if (settling == target) {
                scrubbing = null
                settling = null
            }
        }
        LiquidSlider(
            value = { scrubbing ?: progressOf(positionMs.value, durationMs) },
            onValueChange = {
                settling = null
                scrubbing = snap(it)
            },
            onValueChangeFinished = {
                val target = scrubbing
                heldOn = null
                if (target != null && durationMs > 0) {
                    onSeek((target * durationMs).toLong())
                    settling = target
                }
            },
            valueRange = 0f..1f,
            // A second of a long song is still a step the thumb should take.
            visibilityThreshold = 0.0005f,
            backdrop = backdrop,
            accentColor = accentColor,
            trackColor = trackColor,
            // Small at rest, and grows under the finger to the size it is
            // drawn at.
            thumbSize = DpSize(THUMB_HELD, THUMB_HELD),
            thumbRestScale = 14f / 36f,
            thumbPressedScale = 1f,
            reading = reading,
            readValue = readValue,
            // As tall as the held thumb, or the part of it past the slider's
            // edge was cut off and it came out flattened underneath; but
            // taking the old bar's 28dp in the column, so nothing around it
            // moves.
            modifier = modifier.then(dots).layout { measurable, constraints ->
                val tall = THUMB_HELD.roundToPx()
                val placeable = measurable.measure(
                    constraints.copy(minHeight = tall, maxHeight = tall),
                )
                val room = BAR_ROOM.roundToPx()
                layout(placeable.width, room) {
                    placeable.place(0, (room - placeable.height) / 2)
                }
            },
        )
        return
    }

    val progress = scrubbing ?: progressOf(positionMs.value, durationMs)

    Box(
        modifier
            .then(dots)
            .fillMaxWidth()
            // The touch target is taller than the bar. A 6dp-high capsule is
            // accurate to look at and almost impossible to grab.
            .height(28.dp)
            .sliderSemantics(readValue, 0f..1f, reading = reading) {
                if (durationMs > 0) onSeek((it * durationMs).toLong())
            }
            .pointerInput(durationMs) {
                width = size.width.toFloat()
                detectTapGestures { offset ->
                    if (durationMs > 0) {
                        onSeek(((offset.x / size.width).coerceIn(0f, 1f) * durationMs).toLong())
                    }
                }
            }
            .pointerInput(durationMs) {
                width = size.width.toFloat()
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        scrubbing = (offset.x / size.width).coerceIn(0f, 1f)
                    },
                    onDragEnd = {
                        scrubbing?.let { onSeek((snap(it) * durationMs).toLong()) }
                        scrubbing = null
                    },
                    onDragCancel = { scrubbing = null },
                ) { change, _ ->
                    change.consume()
                    scrubbing = (change.position.x / size.width).coerceIn(0f, 1f)
                }
            },
    ) {
        Box(
            Modifier
                .padding(vertical = 11.dp)
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50))
                .background(trackColor),
        )
        Box(
            Modifier
                .padding(vertical = 11.dp)
                .height(6.dp)
                .clip(RoundedCornerShape(50))
                .background(accentColor)
                .fillMaxHeight()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val w = (constraints.maxWidth * progress).roundToInt()
                    layout(w, placeable.height) { placeable.place(0, 0) }
                },
        )
    }
}
