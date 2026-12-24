/*
 * Synced lyrics view, contributed by @donutnotnut in Discussion #50 and upgraded
 * with the full Lyricofy Apple-Music-style animation engine (multi-active lines,
 * duet alignment, background vocal slide-out, intro countdown, interlude glow
 * dots, staggered wave ripple, above-line blur boost, and smooth Recenter).
 *
 * Its word/letter spring animation is ported from Spicy Lyrics (LyricsAnimator.ts)
 * by Spikerko, https://github.com/Spikerko/spicy-lyrics, which is licensed under
 * the GNU Affero General Public License v3.0. This file is therefore distributed
 * under AGPL-3.0, combined with the rest of Square (GPL-3.0) as section 13 of both
 * licences allows.
 */
package dev.lelonio.square.ui.player

import android.graphics.BlurMaskFilter
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adamglin.PhosphorIcons
import com.adamglin.phosphoricons.Regular
import com.adamglin.phosphoricons.regular.Sparkle
import dev.lelonio.square.backend.lyrics.LyricifyParser
import dev.lelonio.square.data.LyricLine
import dev.lelonio.square.data.LyricWord
import dev.lelonio.square.data.Lyrics
import dev.lelonio.square.data.PreferencesStore.LyricsSyncMode
import dev.lelonio.square.ui.components.changesWithin
import dev.lelonio.square.ui.glass.backdrop.Backdrop
import dev.lelonio.square.ui.glass.pressable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first

/**
 * Lyric visual and animation settings customizable by the user (ported from Lyricofy).
 */
@Immutable
data class LyricVisualSettings(
    val inactiveBlur: Float = 6.0f,
    val glowIntensity: Float = 1.0f,
    val glowRadius: Float = 1.0f,
    val jumpStrength: Float = 1.0f,
    val lyricsSize: Float = 1.0f,
) {
    companion object {
        val DEFAULT = LyricVisualSettings(
            inactiveBlur = 6.0f,
            glowIntensity = 1.0f,
            glowRadius = 1.0f,
            jumpStrength = 1.0f,
            lyricsSize = 1.0f,
        )

        val HIGH_ENERGY = LyricVisualSettings(
            inactiveBlur = 8.0f,
            glowIntensity = 1.8f,
            glowRadius = 1.5f,
            jumpStrength = 1.8f,
            lyricsSize = 1.0f,
        )

        val MINIMAL = LyricVisualSettings(
            inactiveBlur = 0.0f,
            glowIntensity = 0.3f,
            glowRadius = 0.5f,
            jumpStrength = 0.5f,
            lyricsSize = 0.9f,
        )

        val DREAMY_BLOOM = LyricVisualSettings(
            inactiveBlur = 12.0f,
            glowIntensity = 2.2f,
            glowRadius = 2.0f,
            jumpStrength = 1.2f,
            lyricsSize = 1.1f,
        )
    }
}

val LocalLyricVisualSettings = compositionLocalOf { LyricVisualSettings() }

// Apple-style curves ported from Lyricofy: gentle start, long soft landing.
private val AppleEase = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1.0f)
private val AppleSmooth = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)

/** A line that overlaps the newest line by less than this is sync noise, not a real overlap. */
private const val MULTI_ACTIVE_MIN_OVERLAP_MS = 400L

/** How many lines back we look for lines that are still being sung. */
private const val MULTI_ACTIVE_LOOKBACK = 6

/**
 * The direction the song is written in, whatever the app is read in.
 */
fun lyricsDirection(lines: List<LyricLine>, fallback: LayoutDirection): LayoutDirection {
    var ltr = 0
    var rtl = 0
    lines.forEach { line ->
        line.text.forEach { c ->
            when (Character.getDirectionality(c)) {
                Character.DIRECTIONALITY_LEFT_TO_RIGHT -> ltr++
                Character.DIRECTIONALITY_RIGHT_TO_LEFT,
                Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> rtl++
            }
        }
    }
    return when {
        ltr > rtl -> LayoutDirection.Ltr
        rtl > ltr -> LayoutDirection.Rtl
        else -> fallback
    }
}

private fun isLineActiveAt(
    lyrics: List<LyricLine>,
    index: Int,
    activeIndex: Int,
    progress: Long,
    multi: Boolean,
): Boolean {
    if (activeIndex < 0 || index !in lyrics.indices || activeIndex !in lyrics.indices) return false
    val line = lyrics[index]
    if (progress < line.effectiveStartMs) return false
    if (index == activeIndex) return true
    if (!multi || index > activeIndex) return false
    val newest = lyrics[activeIndex]
    return progress < line.effectiveEndMs &&
        (line.effectiveEndMs - newest.effectiveStartMs) >= MULTI_ACTIVE_MIN_OVERLAP_MS
}

/**
 * Atmospheric scroll focus effect ported from Lyricofy: gently dims lines as they
 * drift away from the 22% focal point.
 */
fun Modifier.scrollFocusEffect(
    index: Int,
    lazyListState: LazyListState,
): Modifier = this.graphicsLayer {
    val layoutInfo = lazyListState.layoutInfo
    val visibleItem = layoutInfo.visibleItemsInfo.find { it.index == index }
    val viewportHeight = layoutInfo.viewportSize.height.toFloat()

    alpha = 1f
    translationY = 0f
    scaleX = 1f
    scaleY = 1f
    clip = false

    if (visibleItem != null && viewportHeight > 0f) {
        val focalPointY = viewportHeight * 0.22f
        val itemCenterY = visibleItem.offset + (visibleItem.size / 2f)
        val absDistance = abs(itemCenterY - focalPointY)
        val normalizedDistance = (absDistance / (viewportHeight / 2f)).coerceIn(0f, 1f)
        alpha = (1f - (normalizedDistance * 0.6f)).coerceIn(0.3f, 1f)
        // Dimmed as it is drawn. Put on a layer for it, the line being sung was
        // made again as a whole for every step of a word.
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

/**
 * Gives wrapped content extra space for glow/shadow bleed without affecting layout sizing.
 */
fun Modifier.overflowBounds(extra: Dp) = this.layout { measurable, constraints ->
    val extraPx = extra.roundToPx()
    val paddedConstraints = constraints.copy(
        maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + (extraPx * 2) else constraints.maxWidth,
        maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight + (extraPx * 2) else constraints.maxHeight,
    )
    val placeable = measurable.measure(paddedConstraints)
    val width = (placeable.width - (extraPx * 2)).coerceAtLeast(0)
    val height = (placeable.height - (extraPx * 2)).coerceAtLeast(0)
    layout(width, height) {
        placeable.place(-extraPx, -extraPx)
    }
}

/**
 * Fades an item of the lyrics out towards the top and the bottom of the list.
 *
 * Only the lines that reach into a fade go through a buffer, and theirs stays
 * as it is until the list moves on. The list used to go through one as a whole,
 * made again, masked and copied to the screen for every step of a word lighting
 * up in the middle of it, where nothing fades. And of the screen only the line
 * with that word is drawn again; see [changesWithin].
 */
@Composable
private fun Modifier.fadesAtEnds(index: Int, state: LazyListState): Modifier {
    // More than a line's glow, its jump and its blur reach beyond it.
    val room = 24.dp + 24.dp * LocalLyricVisualSettings.current.glowRadius.coerceAtLeast(1f)
    val reach = with(LocalDensity.current) { room.toPx() }
    val fades = remember(index, state, reach) {
        derivedStateOf {
            val info = state.layoutInfo
            val item = info.visibleItemsInfo.find { it.index == index } ?: return@derivedStateOf true
            val top = item.offset - info.viewportStartOffset
            val height = info.viewportSize.height
            top - reach < height * FADED_UNTIL || top + item.size + reach > height * FADED_FROM
        }
    }
    return this
        // It ends at its bounds: with room for the glow round the words.
        .overflowBounds(room)
        .graphicsLayer {
            compositingStrategy = if (fades.value) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
        .changesWithin()
        .drawWithContent {
            drawContent()
            if (!fades.value) return@drawWithContent
            val info = state.layoutInfo
            val item = info.visibleItemsInfo.find { it.index == index } ?: return@drawWithContent
            val listTop = room.roundToPx() - (item.offset - info.viewportStartOffset).toFloat()
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    FADED_UNTIL to Color.Black,
                    FADED_FROM to Color.Black,
                    1f to Color.Transparent,
                    startY = listTop,
                    endY = listTop + info.viewportSize.height,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
        .padding(room)
}

/** Where the lyrics have faded in from the top, and where they begin to fade out, of the list's height. */
private const val FADED_UNTIL = 0.14f
private const val FADED_FROM = 0.84f

/**
 * Ensures every synced lyric line has word-level timings (timer-estimated when the
 * provider only supplied line timestamps) and extracted parenthesized background
 * vocals, so every synced song renders with full word/syllable karaoke animation.
 */
internal fun prepareAnimatedLines(lyrics: Lyrics): List<LyricLine> {
    if (!lyrics.synced || lyrics.lines.isEmpty()) return lyrics.lines
    val raw = lyrics.lines
    return raw.mapIndexed { index, line ->
        val startMs = line.startTimeMs ?: return@mapIndexed line
        val trimmed = line.text.trim()
        if (trimmed.isEmpty() || trimmed == "♪") return@mapIndexed line

        // Find the next genuinely timed line start (skipping any null-timestamp entries)
        val nextStart = (index + 1 until raw.size)
            .firstNotNullOfOrNull { i -> raw[i].startTimeMs?.takeIf { it > startMs } }

        val computedEnd = line.endTimeMs?.takeIf { it > startMs } ?: if (nextStart != null) {
            val gap = nextStart - startMs
            if (gap >= 11_000L) {
                val estSingMs = (trimmed.length * 140L).coerceIn(3_000L, 7_500L)
                startMs + minOf(gap, estSingMs)
            } else {
                nextStart
            }
        } else {
            startMs + (trimmed.length * 140L).coerceIn(3_000L, 6_000L)
        }
        val safeEnd = computedEnd.coerceAtLeast(startMs + 800L)

        // Re-estimate when words are missing, degenerate (all 0ms), or a multi-word line collapsed into 1 span
        val needsEstimation = line.words.isEmpty() ||
            line.words.all { it.endMs <= it.startMs } ||
            (line.words.size == 1 && line.words[0].text.trim().contains(' '))

        if (!needsEstimation) {
            // Ensure no single word has degenerate 0ms duration that flashes instantly
            val fixedWords = if (line.words.any { it.endMs <= it.startMs }) {
                line.words.mapIndexed { wIdx, w ->
                    if (w.endMs > w.startMs) w
                    else {
                        val nextWStart = line.words.getOrNull(wIdx + 1)?.startMs
                        val fallbackEnd = if (nextWStart != null && nextWStart > w.startMs) nextWStart else w.startMs + 250L
                        w.copy(endMs = fallbackEnd)
                    }
                }
            } else {
                line.words
            }
            return@mapIndexed if (fixedWords !== line.words || line.endTimeMs == null) {
                line.copy(endTimeMs = line.endTimeMs ?: safeEnd, words = fixedWords)
            } else {
                line
            }
        }

        val estimatedWords = LyricifyParser.estimateWordTimings(line.text, startMs, safeEnd)
        val enriched = line.copy(
            endTimeMs = safeEnd,
            words = estimatedWords,
            isEstimatedWords = estimatedWords.isNotEmpty(),
            isBackground = line.isBackground || LyricifyParser.isParenthesisBackgroundText(trimmed),
        )
        if (enriched.backgroundLines.isEmpty()) {
            LyricifyParser.extractBackgroundVocalsFromLine(enriched)
        } else {
            enriched
        }
    }
}

/**
 * Full Lyricofy synced lyrics view:
 *  - 60Hz+ monotonic smooth playback interpolation with seek snap
 *  - Intro countdown glow dots & instrumental interlude glow dots
 *  - Multi-active overlapping lines + duet opposite alignment
 *  - Staggered wave ripple & above-line blur boost on line change
 *  - Attached background vocal slide-out lines
 *  - Closed-form damped springs & cubic-spline per-word / per-letter karaoke fill
 *  - Drag-to-browse auto-scroll pause with floating Recenter pill
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LyricsView(
    lyrics: Lyrics,
    positionMs: State<Long>,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    showTranslation: Boolean = false,
    syncMode: LyricsSyncMode = LyricsSyncMode.SYLLABLE,
    multiActiveLines: Boolean = true,
    backdrop: Backdrop? = null,
    /** Where the song is heard to be at this very moment, when that is known. */
    live: () -> Long? = { null },
    /** A line held down, to be sent as a picture; see LyricCard. */
    onShareLine: ((String) -> Unit)? = null,
    onSeek: (Long) -> Unit,
) {
    val lines = remember(lyrics) { prepareAnimatedLines(lyrics) }
    val listState = remember(lyrics) { LazyListState() }
    var autoScrollPaused by remember(lyrics) { mutableStateOf(false) }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                autoScrollPaused = true
            }
        }
    }

    val playbackSpeed by dev.lelonio.square.playback.AudioEffects.speed.collectAsStateWithLifecycle()
    val smoothProgressState = rememberSmoothPosition(positionMs, isPlaying, lyrics, playbackSpeed, live)
    val playingNow by rememberUpdatedState(isPlaying)
    val songMoving = remember { { playingNow } }

    val activeLyricIndexState = remember(lyrics, lines, smoothProgressState) {
        derivedStateOf {
            if (!lyrics.synced || lines.isEmpty()) return@derivedStateOf -1
            val progress = smoothProgressState.value
            lines.indexOfLast { it.effectiveStartMs <= progress }
        }
    }

    val isDuet = remember(lyrics, lines) { lines.any { it.isOppositeAligned } }
    val hasIntro = remember(lyrics, lines) {
        lyrics.synced && lines.isNotEmpty() && lines.first().effectiveStartMs > 1500L
    }
    val introDuration = if (hasIntro) lines.first().effectiveStartMs else 0L

    val targetIndex by remember(lyrics, lines, hasIntro, introDuration, multiActiveLines, smoothProgressState) {
        derivedStateOf {
            if (!lyrics.synced) return@derivedStateOf -1
            val primaryIndex = activeLyricIndexState.value
            val activeIndex = if (multiActiveLines && primaryIndex > 0) {
                val progress = smoothProgressState.value
                var anchor = primaryIndex
                for (i in (primaryIndex - 1) downTo maxOf(0, primaryIndex - MULTI_ACTIVE_LOOKBACK)) {
                    if (isLineActiveAt(lines, i, primaryIndex, progress, true)) anchor = i
                }
                anchor
            } else {
                primaryIndex
            }
            val isIntroActive = hasIntro && smoothProgressState.value < introDuration
            val rawIndex = if (hasIntro && isIntroActive) 0 else if (hasIntro) activeIndex + 1 else activeIndex
            rawIndex.coerceAtLeast(0)
        }
    }

    // Automatic smooth scrolling to the 22% focal point with AppleSmooth 1000ms curve
    LaunchedEffect(targetIndex, autoScrollPaused, lyrics) {
        if (!lyrics.synced || autoScrollPaused) return@LaunchedEffect
        val totalCount = if (hasIntro) lines.size + 1 else lines.size
        if (targetIndex !in 0 until totalCount) return@LaunchedEffect

        val viewportHeight = snapshotFlow { listState.layoutInfo.viewportSize.height }
            .filter { it > 0 }
            .first()
        val desiredViewportY = (viewportHeight * 0.22f).toInt()
        val currentVisible = listState.layoutInfo.visibleItemsInfo.find { it.index == targetIndex }

        if (currentVisible == null) {
            listState.animateScrollToItem(targetIndex, -desiredViewportY)
        } else {
            val delta = currentVisible.offset - desiredViewportY
            if (abs(delta) > 15) {
                listState.animateScrollBy(
                    value = delta.toFloat(),
                    animationSpec = tween(durationMillis = 1000, easing = AppleSmooth),
                )
            }
        }
    }

    val noOpBringIntoViewSpec = remember {
        object : BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { clip = false },
    ) {
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides noOpBringIntoViewSpec,
            LocalSongMoving provides songMoving,
        ) {
            LazyColumn(
                state = listState,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(top = 64.dp, bottom = 180.dp, start = 0.dp, end = 0.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { clip = false },
            ) {
                if (hasIntro) {
                    item(key = "intro_prelude_dots") {
                        val isIntroActive by remember(lyrics, introDuration, smoothProgressState) {
                            derivedStateOf { smoothProgressState.value < introDuration }
                        }
                        IntroCountdownItem(
                            introDurationMs = introDuration,
                            isActive = isIntroActive,
                            progressProvider = { smoothProgressState.value },
                            onClick = {
                                autoScrollPaused = false
                                onSeek(0L)
                            },
                            modifier = Modifier
                                .fadesAtEnds(index = 0, state = listState)
                                .scrollFocusEffect(index = 0, lazyListState = listState),
                        )
                    }
                }

                val lyricsInstanceKey = System.identityHashCode(lyrics)
                itemsIndexed(
                    items = lines,
                    key = { index, line -> "${lyricsInstanceKey}_${index}_${line.startTimeMs}_${line.text.hashCode()}" },
                ) { index, line ->
                    val itemIndex = if (hasIntro) index + 1 else index
                    val isActive by remember(lyrics, lines, index, multiActiveLines, hasIntro, introDuration, smoothProgressState) {
                        derivedStateOf {
                            if (!lyrics.synced) return@derivedStateOf false
                            val activeIndex = activeLyricIndexState.value
                            val currentProgress = smoothProgressState.value
                            val isIntroActive = hasIntro && currentProgress < introDuration
                            !isIntroActive && isLineActiveAt(lines, index, activeIndex, currentProgress, multiActiveLines)
                        }
                    }

                    val nextLine = lines.getOrNull(index + 1)

                    Column(
                        modifier = Modifier
                            .fadesAtEnds(index = itemIndex, state = listState)
                            .scrollFocusEffect(index = itemIndex, lazyListState = listState),
                    ) {
                        LyricLineItem(
                            line = line,
                            nextLineStartMs = nextLine?.effectiveStartMs,
                            translation = line.translation.takeIf { showTranslation },
                            isActive = isActive,
                            unsynced = !lyrics.synced,
                            isDuet = isDuet,
                            syncMode = syncMode,
                            progressProvider = { smoothProgressState.value },
                            lineChangeTrigger = targetIndex,
                            itemIndex = itemIndex,
                            onLineClick = { targetTimeMs ->
                                autoScrollPaused = false
                                onSeek(targetTimeMs)
                            },
                            onLineHold = onShareLine,
                        )

                        // Instrumental interlude dots whenever there is a >= 7s gap to the next line
                        if (lyrics.synced && nextLine != null && line.text.isNotBlank() && line.text.trim() != "♪") {
                            val currentEnd = line.endTimeMs ?: line.words.maxOfOrNull { it.endMs }
                            if (currentEnd != null) {
                                val effectiveEnd = maxOf(
                                    currentEnd,
                                    line.backgroundLines.maxOfOrNull { it.effectiveEndMs } ?: currentEnd,
                                )
                                val gapMs = nextLine.effectiveStartMs - effectiveEnd
                                if (gapMs >= 7_000L) {
                                    val isInterludeActive by remember(lyrics, effectiveEnd, nextLine.effectiveStartMs, smoothProgressState) {
                                        derivedStateOf {
                                            smoothProgressState.value in effectiveEnd until nextLine.effectiveStartMs
                                        }
                                    }
                                    InterludeDotsItem(
                                        interludeStartMs = effectiveEnd,
                                        interludeEndMs = nextLine.effectiveStartMs,
                                        isActive = isInterludeActive,
                                        progressProvider = { smoothProgressState.value },
                                        onClick = {
                                            autoScrollPaused = false
                                            onSeek(effectiveEnd)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Recenter Floating Pill Button (appears when user manually drags the lyrics list)
        AnimatedVisibility(
            visible = lyrics.synced && autoScrollPaused,
            enter = fadeIn(tween(250)) + expandVertically(tween(250)),
            exit = fadeOut(tween(200)) + shrinkVertically(tween(200)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 18.dp),
        ) {
            val pillShape = RoundedCornerShape(24.dp)
            val onRecenter = { autoScrollPaused = false }
            val content: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = PhosphorIcons.Regular.Sparkle,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = androidx.compose.ui.res.stringResource(dev.lelonio.square.R.string.lyrics_recenter),
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp,
                        ),
                    )
                }
            }

            if (backdrop != null) {
                GlassSurface(
                    backdrop = backdrop,
                    shape = pillShape,
                    modifier = Modifier.pressable(onRecenter, shape = pillShape),
                    content = content,
                )
            } else {
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(Color.White.copy(alpha = 0.18f))
                        .pressable(onRecenter, shape = pillShape),
                ) {
                    content()
                }
            }
        }
    }
}

private const val MAX_EXTRAPOLATION_MS = 650L

/** Whether the song is moving on, asked by what pulses with it; see [PulsingGlowDot]. */
private val LocalSongMoving = staticCompositionLocalOf<() -> Boolean> { { true } }

/**
 * The position the words follow, frame by frame: what is heard ([live], for
 * music of this phone's own), and otherwise [source], read a few times a
 * second and gone on from by the clock. See [Glide].
 */
@Composable
internal fun rememberSmoothPosition(
    source: State<Long>,
    isPlaying: Boolean,
    lyrics: Lyrics,
    speed: Float = 1f,
    live: () -> Long? = { null },
): State<Long> {
    val smoothed = remember(source, lyrics) { mutableLongStateOf(source.value) }
    val heard by androidx.compose.runtime.rememberUpdatedState(live)

    LaunchedEffect(source, isPlaying, lyrics, speed) {
        if (!isPlaying) {
            snapshotFlow { source.value }.collect { smoothed.longValue = it }
            return@LaunchedEffect
        }
        val rate = speed.takeIf { it > 0f } ?: 1f
        val glide = Glide()
        var told = source.value
        var toldAt = SystemClock.elapsedRealtime()
        while (true) {
            withFrameNanos { frame ->
                if (source.value != told) {
                    told = source.value
                    toldAt = SystemClock.elapsedRealtime()
                }
                val at = heard() ?: run {
                    val since = (SystemClock.elapsedRealtime() - toldAt).coerceAtMost(MAX_EXTRAPOLATION_MS)
                    told + (since * rate).toLong()
                }
                smoothed.longValue = glide.next(at, frame / 1_000_000.0, rate)
            }
        }
    }

    return smoothed
}

// ============================================================================
// INTRO COUNTDOWN & INTERLUDE PULSING GLOW DOTS (Ported from Lyricofy)
// ============================================================================

@Composable
private fun IntroCountdownItem(
    introDurationMs: Long,
    isActive: Boolean,
    progressProvider: () -> Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDot1Active by remember(introDurationMs) { derivedStateOf { progressProvider() >= 0L } }
    val isDot2Active by remember(introDurationMs) { derivedStateOf { progressProvider() >= introDurationMs / 3 } }
    val isDot3Active by remember(introDurationMs) { derivedStateOf { progressProvider() >= (2 * introDurationMs) / 3 } }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 36.dp, bottom = 18.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            PulsingGlowDot(isActive = isActive && isDot1Active, activeColor = Color.White, isLooping = true, staggerDelay = 0)
            PulsingGlowDot(isActive = isActive && isDot2Active, activeColor = Color.White, isLooping = true, staggerDelay = 200)
            PulsingGlowDot(isActive = isActive && isDot3Active, activeColor = Color.White, isLooping = true, staggerDelay = 400)
        }
    }
}

@Composable
private fun InterludeDotsItem(
    interludeStartMs: Long,
    interludeEndMs: Long,
    isActive: Boolean,
    progressProvider: () -> Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = (interludeEndMs - interludeStartMs).coerceAtLeast(1L)
    val progress by remember(interludeStartMs, interludeEndMs) {
        derivedStateOf {
            ((progressProvider() - interludeStartMs).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            PulsingGlowDot(isActive = isActive && progress >= 0.25f, activeColor = Color.White, isLooping = true, staggerDelay = 0)
            PulsingGlowDot(isActive = isActive && progress >= 0.50f, activeColor = Color.White, isLooping = true, staggerDelay = 200)
            PulsingGlowDot(isActive = isActive && progress >= 0.75f, activeColor = Color.White, isLooping = true, staggerDelay = 400)
        }
    }
}

@Composable
private fun PulsingGlowDot(
    isActive: Boolean,
    activeColor: Color,
    isLooping: Boolean = false,
    staggerDelay: Int = 0,
) {
    val visualSettings = LocalLyricVisualSettings.current

    val playing = LocalSongMoving.current
    val jumpProgress = remember { Animatable(0f) }
    LaunchedEffect(isActive, isLooping) {
        if (isActive) {
            if (isLooping) {
                delay(staggerDelay.toLong())
                while (isActive) {
                    // Paused, the pulse under way is finished and no other
                    // begun. Going on, the dots wait for each other again: all
                    // three began at once, and the wave was gone.
                    if (!playing()) {
                        snapshotFlow { playing() }.first { it }
                        delay(staggerDelay.toLong())
                    }
                    jumpProgress.animateTo(1f, tween(1800, easing = AppleEase))
                    jumpProgress.snapTo(0f)
                }
            } else {
                jumpProgress.animateTo(1f, tween(1500, easing = AppleEase))
            }
        } else {
            jumpProgress.animateTo(0f, tween(500))
        }
    }

    val t = jumpProgress.value
    val gracefulCurve = 16f * t * t * (1f - t) * (1f - t)
    val jumpY = -12f * gracefulCurve * visualSettings.jumpStrength.coerceIn(0.25f, 2.5f)

    val glowEntrance by animateFloatAsState(
        targetValue = if (isActive) 1f else 0f,
        animationSpec = tween(durationMillis = 800, easing = AppleSmooth),
        label = "dotGlowEntrance",
    )

    val alpha by animateFloatAsState(
        targetValue = if (isActive) 1.0f else 0.35f,
        animationSpec = tween(durationMillis = 900, easing = AppleSmooth),
        label = "dotAlpha",
    )

    val glowIntensity = visualSettings.glowIntensity
    val glowRadius = visualSettings.glowRadius
    val lyricsSize = visualSettings.lyricsSize

    Box(
        modifier = Modifier.size(13.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .requiredSize(61.dp)
                .graphicsLayer {
                    translationY = jumpY
                    this.alpha = alpha
                }
                .drawBehind {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val coreRadius = 13.dp.toPx() / 2f

                    if (glowEntrance > 0.01f && glowIntensity > 0f && glowRadius > 0f) {
                        val blurRadius = (15f * glowIntensity * glowRadius * lyricsSize).coerceIn(1f, 45f)
                        drawIntoCanvas { canvas ->
                            val paint = Paint().asFrameworkPaint().apply {
                                color = activeColor.toArgb()
                                val pulse = 0.85f + (0.15f * gracefulCurve)
                                setAlpha((255 * 0.75f * glowIntensity * glowEntrance * pulse).toInt().coerceIn(0, 255))
                                maskFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
                            }
                            canvas.nativeCanvas.drawCircle(
                                center.x,
                                center.y,
                                coreRadius + (blurRadius / 4f),
                                paint,
                            )
                        }
                    }

                    drawCircle(
                        color = activeColor,
                        radius = coreRadius,
                        center = center,
                    )
                },
        )
    }
}

// ============================================================================
// WORD SPACING RESOLVER (Compatible with both Lyricofy & Square providers)
// ============================================================================

private fun resolveWordPieces(line: LyricLine): List<Pair<LyricWord, String>> {
    if (line.words.isEmpty()) return emptyList()
    val preservesSpacing = line.words.any { it.text.endsWith(" ") || it.text.startsWith(" ") }
    val rawWords = if (preservesSpacing) {
        line.words
    } else {
        var at = 0
        line.words.map { word ->
            val start = line.text.indexOf(word.text, at).takeIf { it >= 0 } ?: at
            var stop = (start + word.text.length).coerceAtMost(line.text.length)
            while (stop < line.text.length && line.text[stop].isWhitespace()) stop++
            at = stop
            val piece = if (start < stop) line.text.substring(start, stop) else word.text
            word.copy(text = piece)
        }
    }
    return LyricifyParser.normalizeWordSpacing(rawWords).map { it to it.text }
}

/**
 * Groups consecutive intra-word syllable pieces (pieces that do NOT end with whitespace,
 * and are not standalone CJK characters) into indivisible word clusters so [FlowRow]
 * never breaks a word like "control" or "emotional" across two lines while still
 * animating every syllable individually.
 */
private fun groupSyllablesIntoWords(
    pieces: List<Pair<LyricWord, String>>,
): List<List<Pair<LyricWord, String>>> {
    if (pieces.isEmpty()) return emptyList()
    val groups = mutableListOf<MutableList<Pair<LyricWord, String>>>()
    var current = mutableListOf<Pair<LyricWord, String>>()
    for (entry in pieces) {
        val text = entry.second
        current.add(entry)
        val trimmed = text.trimEnd()
        val isCjkBreak = trimmed.length == 1 && trimmed[0].let { c ->
            c.code in 0x4E00..0x9FFF || c.code in 0x3040..0x30FF || c.code in 0xAC00..0xD7AF
        }
        val endsWord = text.lastOrNull()?.isWhitespace() == true || isCjkBreak
        if (endsWord) {
            groups.add(current)
            current = mutableListOf()
        }
    }
    if (current.isNotEmpty()) groups.add(current)
    return groups
}

// ============================================================================
// LYRIC LINE ITEM & BACKGROUND VOCAL LINE ITEM (Ported from Lyricofy)
// ============================================================================

/**
 * Inactive twin of [SyllableSyncLine]. Identical FlowRow and word splits so
 * activating/deactivating a line never causes text re-wrapping or vertical jumps.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StaticWordsLine(
    line: LyricLine,
    isBackground: Boolean,
    isOppositeAligned: Boolean,
) {
    val wordGroups = remember(line.text, line.words) {
        groupSyllablesIntoWords(resolveWordPieces(line))
    }
    val style = lyricTextStyle(isBackground = isBackground)

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = if (isOppositeAligned) Arrangement.End else Arrangement.Start,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        wordGroups.forEach { group ->
            Row(modifier = Modifier.wrapContentWidth()) {
                group.forEach { (_, piece) ->
                    val text = piece.trimEnd()
                    Text(
                        text = if (text.isEmpty()) piece else text,
                        color = Color.White,
                        softWrap = false,
                        style = style,
                    )
                    if (text.isNotEmpty() && piece.length > text.length) {
                        Text(text = " ", color = Color.Transparent, softWrap = false, style = style)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LyricLineItem(
    line: LyricLine,
    nextLineStartMs: Long?,
    translation: String?,
    isActive: Boolean,
    unsynced: Boolean,
    isDuet: Boolean,
    syncMode: LyricsSyncMode,
    progressProvider: () -> Long,
    lineChangeTrigger: Int,
    itemIndex: Int,
    onLineClick: (Long) -> Unit,
    onLineHold: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val visualSettings = LocalLyricVisualSettings.current
    val isBg = line.isBackground
    val isOpposite = line.isOppositeAligned
    val highlighted = isActive || unsynced

    val targetAlpha = when {
        unsynced -> 1.0f
        isBg -> if (isActive) 0.60f else 0.30f
        else -> if (isActive) 1.0f else 0.35f
    }
    val targetScale = if (highlighted) 1.0f else 0.92f
    val targetBlur = if (highlighted) 0f else visualSettings.inactiveBlur

    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = 1000, easing = AppleSmooth),
        label = "lyricAlpha",
    )

    // Gentle staggered wave ripple across lines on line change
    val staggeredVerticalOffset = remember { Animatable(0f) }
    LaunchedEffect(lineChangeTrigger) {
        if (unsynced || lineChangeTrigger <= 0) return@LaunchedEffect
        val distance = abs(itemIndex - lineChangeTrigger)
        delay((distance * 60L).coerceAtMost(600L))
        staggeredVerticalOffset.animateTo(-8f * visualSettings.lyricsSize, tween(550, easing = AppleEase))
        staggeredVerticalOffset.animateTo(0f, tween(950, easing = AppleSmooth))
    }

    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = 0.85f,
            stiffness = 120f,
        ),
        label = "lyricScale",
    )

    val isLineDirectlyAbove = !unsynced && itemIndex == lineChangeTrigger - 1
    val aboveBlurBoost = remember { Animatable(0f) }
    LaunchedEffect(lineChangeTrigger) {
        if (isLineDirectlyAbove) {
            aboveBlurBoost.snapTo(1f)
            aboveBlurBoost.animateTo(0f, tween(1000, easing = AppleSmooth))
        }
    }

    val animatedBlur by animateFloatAsState(
        targetValue = targetBlur,
        animationSpec = tween(durationMillis = 1000, easing = AppleSmooth),
        label = "lyricBlur",
    )
    val blurred by remember { derivedStateOf { animatedBlur + (aboveBlurBoost.value * 4f) > LEAST_BLUR } }
    val originX = if (isOpposite) 1f else 0f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onLongClick = onLineHold
                    ?.takeIf { line.text.isNotBlank() && line.text.trim() != "♪" }
                    ?.let { hold -> { hold(line.text) } },
            ) { if (!unsynced && line.startTimeMs != null) onLineClick(line.effectiveStartMs) }
            .overflowBounds(16.dp)
            .graphicsLayer {
                scaleX = animatedScale
                scaleY = animatedScale
                alpha = animatedAlpha
                translationY = staggeredVerticalOffset.value
                transformOrigin = TransformOrigin(originX, 0.5f)
                clip = false
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .then(
                // On a layer of its own, there while the line is out of focus. A
                // layer that has had an effect goes on drawing into a buffer
                // without it, and the line being sung went through that one
                // whole for every step of a word.
                if (blurred && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Modifier.graphicsLayer {
                        val blur = animatedBlur + (aboveBlurBoost.value * 4f)
                        renderEffect = if (blur > LEAST_BLUR) {
                            RenderEffect
                                .createBlurEffect(blur, blur, Shader.TileMode.DECAL)
                                .asComposeRenderEffect()
                        } else {
                            null
                        }
                    }
                } else {
                    Modifier
                },
            )
            .padding(start = 24.dp, end = 16.dp, top = 19.dp, bottom = 19.dp)
            .zIndex(if (highlighted) 100f else 1f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(if (isDuet) 0.92f else 1f)
                .align(if (isOpposite) Alignment.CenterEnd else Alignment.CenterStart)
                .graphicsLayer { clip = false },
            horizontalAlignment = if (isOpposite) Alignment.End else Alignment.Start,
        ) {
            val syllableMode = syncMode == LyricsSyncMode.SYLLABLE || syncMode == LyricsSyncMode.WORD
            val hasWords = line.words.isNotEmpty()
            val isInterludeLine = line.text.isBlank() || line.text.trim() == "♪"

            if (!unsynced && !isInterludeLine && syllableMode && hasWords) {
                if (isActive) {
                    SyllableSyncLine(
                        line = line,
                        syncMode = syncMode,
                        progressProvider = progressProvider,
                        isBackground = isBg,
                        isOppositeAligned = isOpposite,
                    )
                } else {
                    StaticWordsLine(
                        line = line,
                        isBackground = isBg,
                        isOppositeAligned = isOpposite,
                    )
                }
            } else if (!unsynced && isInterludeLine) {
                val startMs = line.startTimeMs ?: 0L
                val endMs = line.endTimeMs ?: nextLineStartMs ?: (startMs + 4_000L)
                val duration = (endMs - startMs).coerceAtLeast(1L)
                val progress by remember(startMs, endMs) {
                    derivedStateOf {
                        ((progressProvider() - startMs).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
                    }
                }
                val dotGroupScale by animateFloatAsState(
                    targetValue = if (isActive) 1f else 0f,
                    animationSpec = if (isActive) {
                        tween(durationMillis = 600, easing = AppleSmooth)
                    } else {
                        tween(durationMillis = 700, easing = AppleEase)
                    },
                    label = "interludeDotGroupScale",
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    modifier = Modifier
                        .graphicsLayer {
                            scaleX = dotGroupScale
                            scaleY = dotGroupScale
                        }
                        .padding(vertical = 12.dp),
                ) {
                    PulsingGlowDot(isActive = isActive && progress >= 0.25f, activeColor = Color.White, isLooping = true, staggerDelay = 0)
                    PulsingGlowDot(isActive = isActive && progress >= 0.50f, activeColor = Color.White, isLooping = true, staggerDelay = 200)
                    PulsingGlowDot(isActive = isActive && progress >= 0.75f, activeColor = Color.White, isLooping = true, staggerDelay = 400)
                }
            } else {
                val shadowBlur = (if (isBg) 8f else 10f) * visualSettings.glowIntensity * visualSettings.glowRadius * visualSettings.lyricsSize
                val shadowAlpha = ((if (isBg) 0.50f else 0.85f) * visualSettings.glowIntensity).coerceIn(0f, 1f)
                val style = lyricTextStyle(isBackground = isBg)

                Text(
                    text = line.text,
                    modifier = Modifier.fillMaxWidth(),
                    color = if (isBg && highlighted) Color.White.copy(alpha = 0.85f) else Color.White,
                    textAlign = if (isOpposite) TextAlign.End else TextAlign.Start,
                    softWrap = true,
                    style = style.copy(
                        shadow = if (highlighted && !unsynced && shadowAlpha > 0f && shadowBlur > 0f) {
                            Shadow(
                                color = Color.White.copy(alpha = shadowAlpha),
                                offset = Offset.Zero,
                                blurRadius = shadowBlur,
                            )
                        } else {
                            null
                        },
                    ),
                )
            }

            // Attached background vocal lines slide out smoothly from beneath the active line
            if (line.backgroundLines.isNotEmpty()) {
                AnimatedVisibility(
                    visible = isActive || unsynced,
                    enter = expandVertically(
                        animationSpec = tween(750, easing = AppleSmooth),
                        expandFrom = Alignment.Top,
                    ) + slideInVertically(
                        animationSpec = tween(750, easing = AppleSmooth),
                        initialOffsetY = { -it / 2 },
                    ) + fadeIn(tween(650, easing = AppleSmooth)),
                    exit = shrinkVertically(
                        animationSpec = tween(550, easing = AppleSmooth),
                        shrinkTowards = Alignment.Top,
                    ) + slideOutVertically(
                        animationSpec = tween(550, easing = AppleSmooth),
                        targetOffsetY = { -it / 2 },
                    ) + fadeOut(tween(400, easing = AppleSmooth)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = if (isOpposite) Alignment.End else Alignment.Start,
                    ) {
                        Spacer(modifier = Modifier.height(4.dp))
                        line.backgroundLines.forEachIndexed { bgIdx, bgLine ->
                            val bgStart = bgLine.startTimeMs ?: line.effectiveStartMs
                            val bgEnd = bgLine.effectiveEndMs
                            val isBgActive by remember(bgIdx, bgStart, bgEnd, unsynced) {
                                derivedStateOf {
                                    unsynced || progressProvider() in bgStart..bgEnd
                                }
                            }
                            BackgroundVocalLineItem(
                                line = bgLine,
                                isActive = isBgActive,
                                unsynced = unsynced,
                                syncMode = syncMode,
                                progressProvider = progressProvider,
                            )
                        }
                    }
                }
            }

            // Listener-language translation / romanization (Square feature preserved)
            if (!translation.isNullOrBlank()) {
                Text(
                    text = translation,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = (19 * visualSettings.lyricsSize).sp,
                        lineHeight = (24 * visualSettings.lyricsSize).sp,
                    ),
                    color = Color.White.copy(alpha = 0.68f),
                    textAlign = if (isOpposite) TextAlign.End else TextAlign.Start,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/**
 * Renders attached background vocal lines with 75% font size, 600 weight, 60% lit opacity.
 */
@Composable
private fun BackgroundVocalLineItem(
    line: LyricLine,
    isActive: Boolean,
    unsynced: Boolean,
    syncMode: LyricsSyncMode,
    progressProvider: () -> Long,
    modifier: Modifier = Modifier,
) {
    val visualSettings = LocalLyricVisualSettings.current
    val isOpposite = line.isOppositeAligned

    val targetAlpha = if (isActive || unsynced) 0.60f else 0.30f
    val targetScale = if (isActive || unsynced) 1.0f else 0.92f
    val targetBlur = if (isActive || unsynced) 0f else visualSettings.inactiveBlur

    val animatedAlpha by animateFloatAsState(
        targetValue = targetAlpha,
        animationSpec = tween(durationMillis = 1000, easing = AppleSmooth),
        label = "bgLyricAlpha",
    )

    val animatedScale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(dampingRatio = 0.85f, stiffness = 120f),
        label = "bgLyricScale",
    )

    val animatedBlur by animateFloatAsState(
        targetValue = targetBlur,
        animationSpec = tween(durationMillis = 1000, easing = AppleSmooth),
        label = "bgLyricBlur",
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = animatedScale
                scaleY = animatedScale
                alpha = animatedAlpha
                transformOrigin = TransformOrigin(if (isOpposite) 1f else 0f, 0.5f)
                clip = false
                compositingStrategy = CompositingStrategy.ModulateAlpha

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    renderEffect = if (animatedBlur > 0.4f) {
                        RenderEffect
                            .createBlurEffect(animatedBlur, animatedBlur, Shader.TileMode.DECAL)
                            .asComposeRenderEffect()
                    } else {
                        null
                    }
                }
            }
            .padding(vertical = 2.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = if (isOpposite) Alignment.End else Alignment.Start,
        ) {
            val syllableMode = syncMode == LyricsSyncMode.SYLLABLE || syncMode == LyricsSyncMode.WORD
            if (!unsynced && syllableMode && line.words.isNotEmpty()) {
                if (isActive) {
                    SyllableSyncLine(
                        line = line,
                        syncMode = syncMode,
                        progressProvider = progressProvider,
                        isBackground = true,
                        isOppositeAligned = isOpposite,
                    )
                } else {
                    StaticWordsLine(
                        line = line,
                        isBackground = true,
                        isOppositeAligned = isOpposite,
                    )
                }
            } else {
                val shadowBlur = 8f * visualSettings.glowIntensity * visualSettings.glowRadius * visualSettings.lyricsSize
                val shadowAlpha = (0.50f * visualSettings.glowIntensity).coerceIn(0f, 1f)
                Text(
                    text = line.text,
                    modifier = Modifier.fillMaxWidth(),
                    color = Color.White,
                    textAlign = if (isOpposite) TextAlign.End else TextAlign.Start,
                    softWrap = true,
                    style = lyricTextStyle(isBackground = true).copy(
                        shadow = if (isActive && !unsynced && shadowAlpha > 0f && shadowBlur > 0f) {
                            Shadow(
                                color = Color.White.copy(alpha = shadowAlpha),
                                offset = Offset.Zero,
                                blurRadius = shadowBlur,
                            )
                        } else {
                            null
                        },
                    ),
                )
            }
        }
    }
}

// ============================================================================
// CHARACTER TIMING & SYLLABLE / WORD KARAOKE ENGINE
// ============================================================================

@Immutable
data class CharacterTiming(
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val isWhitespace: Boolean,
) {
    val char: Char get() = text.firstOrNull() ?: ' '
}

private const val LETTER_OPEN_BRACKETS = "([（【{《"
private const val LETTER_CLOSE_BRACKETS = ")]）】}》"

fun calculateCharacterTimings(word: LyricWord, piece: String): List<CharacterTiming> {
    val text = piece.trimEnd()
    if (text.isEmpty()) return emptyList()

    val tokens = mutableListOf<Pair<String, Boolean>>()
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch.isWhitespace()) {
            tokens.add(ch.toString() to true)
            i++
        } else if (ch in LETTER_OPEN_BRACKETS) {
            val sb = StringBuilder()
            while (i < text.length && text[i] in LETTER_OPEN_BRACKETS) {
                sb.append(text[i])
                i++
            }
            if (i < text.length && !text[i].isWhitespace() && text[i] !in LETTER_CLOSE_BRACKETS) {
                sb.append(text[i])
                i++
            }
            while (i < text.length && text[i] in LETTER_CLOSE_BRACKETS) {
                sb.append(text[i])
                i++
            }
            tokens.add(sb.toString() to false)
        } else if (ch in LETTER_CLOSE_BRACKETS && tokens.isNotEmpty() && !tokens.last().second) {
            val prev = tokens.removeAt(tokens.lastIndex)
            tokens.add((prev.first + ch) to false)
            i++
        } else {
            val sb = StringBuilder().append(ch)
            i++
            while (i < text.length && text[i] in LETTER_CLOSE_BRACKETS) {
                sb.append(text[i])
                i++
            }
            tokens.add(sb.toString() to false)
        }
    }

    val durationMs = (word.endMs - word.startMs).coerceAtLeast(1L)
    val visibleCount = tokens.count { !it.second }

    if (visibleCount == 0) {
        return tokens.map { (cluster, _) -> CharacterTiming(cluster, word.startMs, word.endMs, isWhitespace = true) }
    }

    var visibleIndex = 0
    return tokens.map { (cluster, isSpace) ->
        if (isSpace) {
            val start = if (visibleIndex == 0) word.startMs else word.startMs + (durationMs * visibleIndex) / visibleCount
            CharacterTiming(cluster, start, word.endMs, isWhitespace = true)
        } else {
            val start = word.startMs + (durationMs * visibleIndex) / visibleCount
            val end = word.startMs + (durationMs * (visibleIndex + 1)) / visibleCount
            visibleIndex++
            CharacterTiming(cluster, start, end, isWhitespace = false)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SyllableSyncLine(
    line: LyricLine,
    syncMode: LyricsSyncMode = LyricsSyncMode.SYLLABLE,
    progressProvider: () -> Long,
    isBackground: Boolean = false,
    isOppositeAligned: Boolean = false,
) {
    val wordGroups = remember(line.text, line.words) {
        groupSyllablesIntoWords(resolveWordPieces(line))
    }

    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = if (isOppositeAligned) Arrangement.End else Arrangement.Start,
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        wordGroups.forEach { group ->
            Row(modifier = Modifier.wrapContentWidth()) {
                group.forEach { (word, piece) ->
                    KaraokeWordItem(
                        word = word,
                        piece = piece,
                        syncMode = syncMode,
                        progressProvider = progressProvider,
                        isBackground = isBackground,
                        isOppositeAligned = isOppositeAligned,
                    )
                }
            }
        }
    }
}

/** Natural cubic spline, equivalent to `cubic-spline`'s `.at(x)`. */
class NaturalCubicSpline(private val xs: FloatArray, private val ys: FloatArray) {
    private val y2 = FloatArray(xs.size)

    init {
        val n = xs.size
        val u = FloatArray(n)
        for (i in 1 until n - 1) {
            val sig = (xs[i] - xs[i - 1]) / (xs[i + 1] - xs[i - 1])
            val p = sig * y2[i - 1] + 2f
            y2[i] = (sig - 1f) / p
            val d = (ys[i + 1] - ys[i]) / (xs[i + 1] - xs[i]) - (ys[i] - ys[i - 1]) / (xs[i] - xs[i - 1])
            u[i] = (6f * d / (xs[i + 1] - xs[i - 1]) - sig * u[i - 1]) / p
        }
        y2[n - 1] = 0f
        for (k in n - 2 downTo 0) y2[k] = y2[k] * y2[k + 1] + u[k]
    }

    fun at(x: Float): Float {
        var lo = 0
        var hi = xs.size - 1
        while (hi - lo > 1) {
            val mid = (hi + lo) / 2
            if (xs[mid] > x) hi = mid else lo = mid
        }
        val h = xs[hi] - xs[lo]
        val a = (xs[hi] - x) / h
        val b = (x - xs[lo]) / h
        return a * ys[lo] + b * ys[hi] +
            ((a * a * a - a) * y2[lo] + (b * b * b - b) * y2[hi]) * (h * h) / 6f
    }
}

/** Frame-rate independent closed-form damped spring. */
class LyricSpring(initial: Float, private val frequency: Float, private val damping: Float) {
    private var position = initial
    private var velocity = 0f
    private var goal = initial

    fun setGoal(newGoal: Float, instant: Boolean = false) {
        goal = newGoal
        if (instant) {
            position = newGoal
            velocity = 0f
        }
    }

    /** Where it is going, and no longer moving: another step changes nothing to be seen. */
    fun rests(): Boolean = abs(position - goal) < SETTLED && abs(velocity) < SETTLED

    fun step(dt: Float): Float {
        if (dt <= 0f) return position
        val w = frequency * 2f * Math.PI.toFloat()
        val offset = position - goal
        val decay = exp(-damping * w * dt)
        if (damping < 1f) {
            val c = sqrt(1f - damping * damping)
            val i = cos(w * c * dt)
            val j = sin(w * c * dt)
            val y = j / c
            val z = j / (w * c)
            position = (offset * (i + damping * y) + velocity * z) * decay + goal
            velocity = (velocity * (i - damping * y) - offset * (w * y)) * decay
        } else {
            position = (velocity * dt + offset * (1f + w * dt)) * decay + goal
            velocity = (velocity - w * dt * (velocity + w * offset)) * decay
        }
        return position
    }
}

/** Less than this from its goal a spring counts as there: a twentieth of a pixel at the most. */
private const val SETTLED = 0.0005f

private val WordScaleSpline = NaturalCubicSpline(floatArrayOf(0f, 0.7f, 1f), floatArrayOf(0.95f, 1.0505f, 1f))
private val WordYOffsetSpline = NaturalCubicSpline(floatArrayOf(0f, 0.9f, 1f), floatArrayOf(1f / 100f, -(1f / 60f), 0f))
private val LetterScaleSpline = NaturalCubicSpline(floatArrayOf(0f, 0.7f, 1f), floatArrayOf(0.95f, 1.175f, 1f))
private val LetterYOffsetSpline = NaturalCubicSpline(floatArrayOf(0f, 0.9f, 1f), floatArrayOf(1f / 100f, -(1f / 56f), 0f))
private val GlowSpline = NaturalCubicSpline(floatArrayOf(0f, 0.15f, 0.6f, 1f), floatArrayOf(0f, 1f, 1f, 0f))

private const val SUNG_LETTER_GLOW = 0.2f
private const val LIT_ALPHA = 0.85f
private const val UNLIT_ALPHA = 0.35f
private const val GRADIENT_SOFT_EDGE = 0.2f
private const val GRADIENT_REST = -0.2f
private const val LETTER_GROUP_MIN_MS = 1000L

@Stable
class GlyphAnimState(initialScale: Float, initialYOffset: Float) {
    val scale = mutableFloatStateOf(initialScale)
    val yOffset = mutableFloatStateOf(initialYOffset)
    val glow = mutableFloatStateOf(0f)
    val gradient = mutableFloatStateOf(GRADIENT_REST)
}

// Tuned Lyricofy spring parameters: smoother, creamier settle
private class GlyphSprings(scale: Float, yOffset: Float, glow: Float) {
    val scale = LyricSpring(scale, 0.70f, 0.75f)
    val yOffset = LyricSpring(yOffset, 1.10f, 0.60f)
    val glow = LyricSpring(glow, 0.90f, 0.70f)

    fun rest(): Boolean = scale.rests() && yOffset.rests() && glow.rests()
}

private fun phaseOf(now: Long, start: Long, end: Long): Int = when {
    now < start -> 0
    now >= end -> 2
    else -> 1
}

private fun progressOf(now: Long, start: Long, end: Long): Float = when {
    now <= start -> 0f
    now >= end -> 1f
    else -> (now - start).toFloat() / (end - start).toFloat()
}

@Composable
fun KaraokeWordItem(
    word: LyricWord,
    piece: String,
    syncMode: LyricsSyncMode = LyricsSyncMode.SYLLABLE,
    progressProvider: () -> Long,
    isBackground: Boolean = false,
    isOppositeAligned: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val visualSettings = LocalLyricVisualSettings.current
    val charTimings = remember(word, piece) { calculateCharacterTimings(word, piece) }
    val isLetterGroup = remember(word, piece, syncMode) {
        syncMode == LyricsSyncMode.SYLLABLE &&
            charTimings.count { !it.isWhitespace } > 1 &&
            (word.endMs - word.startMs) >= LETTER_GROUP_MIN_MS
    }
    val jumpPadding = (20.dp * visualSettings.jumpStrength).coerceAtLeast(12.dp)

    if (isLetterGroup) {
        val space = remember(piece) { piece.substring(piece.trimEnd().length) }
        Row(modifier = modifier.wrapContentWidth()) {
            KaraokeLetterGroup(
                word = word,
                charTimings = charTimings,
                progressProvider = progressProvider,
                jumpPadding = jumpPadding,
                isBackground = isBackground,
                isOppositeAligned = isOppositeAligned,
            )
            if (space.isNotEmpty()) {
                Text(
                    text = space,
                    color = Color.Transparent,
                    softWrap = false,
                    style = lyricTextStyle(isBackground = isBackground),
                )
            }
        }
    } else {
        KaraokePlainWord(
            word = word,
            piece = piece,
            progressProvider = progressProvider,
            jumpPadding = jumpPadding,
            isBackground = isBackground,
            isOppositeAligned = isOppositeAligned,
            modifier = modifier,
        )
    }
}

/**
 * [text], lit up to where [anim] has got to.
 *
 * What lights it is a layer that is pushed across the word, not a gradient drawn
 * at another place each time. Anything drawn again in a window of Compose has the
 * whole window made again, and with a word always on its way that was the cover,
 * the glass and every other line on every frame of a song. A layer that is only
 * moved leaves all of them be.
 */
@Composable
private fun GradientGlyphText(
    text: String,
    style: TextStyle,
    anim: GlyphAnimState,
    isBackground: Boolean = false,
) {
    val litAlpha = if (isBackground) 0.60f else LIT_ALPHA
    val unlitAlpha = if (isBackground) 0.30f else UNLIT_ALPHA

    Box(Modifier.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
        Text(
            text = text,
            color = Color.White,
            softWrap = false,
            style = style,
        )
        Box(
            Modifier
                .matchParentSize()
                // As wide as it takes to cover the word at either end of its way.
                .layout { measurable, constraints ->
                    val width = constraints.maxWidth
                    val mask = measurable.measure(
                        Constraints.fixed((width * MASK_WIDTHS).roundToInt() + 2, constraints.maxHeight),
                    )
                    layout(width, constraints.maxHeight) {
                        mask.placeWithLayer(-(width * MASK_LIT).roundToInt() - 1, 0) {
                            translationX = anim.gradient.floatValue * width
                            blendMode = BlendMode.DstIn
                        }
                    }
                }
                .drawBehind {
                    val word = (size.width - 2f) / MASK_WIDTHS
                    val start = (word * MASK_LIT).roundToInt() + 1f
                    drawRect(
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = litAlpha),
                                Color.Black.copy(alpha = unlitAlpha),
                            ),
                            startX = start,
                            endX = start + word * GRADIENT_SOFT_EDGE,
                        ),
                    )
                },
        )
    }
}

/** How far the lit part of the mask reaches, and all of it, in widths of the word. */
private const val MASK_LIT = 1.05f
private const val MASK_WIDTHS = 2.3f

/**
 * The light round [text], as strong and as wide as [anim] has it glow.
 *
 * It widens as it gets stronger. Drawn again at every step of that it had the
 * whole window made again, and as a blur of a layer it took several passes for
 * each letter. So it is drawn a few times over, each at a width of its own, and
 * what changes is only how much is seen of each; see [GradientGlyphText].
 */
@Composable
private fun GlowGlyphText(
    text: String,
    style: TextStyle,
    anim: GlyphAnimState,
    alphaPerGlow: Float,
    blurBase: Float,
    blurPerGlow: Float,
    widths: Int,
) {
    val visualSettings = LocalLyricVisualSettings.current
    val density = LocalDensity.current.density
    val glows by remember(anim) { derivedStateOf { anim.glow.floatValue >= LEAST_GLOW } }
    if (!glows || visualSettings.glowIntensity <= 0f || visualSettings.glowRadius <= 0f) return
    val measurer = rememberTextMeasurer()
    val word = remember(measurer, text, style) { measurer.measure(text, style, softWrap = false) }
    val size = with(LocalDensity.current) { DpSize(word.size.width.toDp(), word.size.height.toDp()) }
    Box(Modifier.size(size)) {
        for (i in 1..widths) {
            val shadow = Shadow(
                // Not quite opaque: the platform gives one that is the text's
                // own alpha, and the text is not drawn.
                color = Color(0xFEFFFFFF),
                offset = Offset.Zero,
                blurRadius = (blurBase + blurPerGlow * i / widths) * density * visualSettings.glowRadius,
            )
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val g = anim.glow.floatValue.coerceAtLeast(0f)
                        // Between two of the widths, some of either.
                        val at = (g * widths).coerceIn(1f, widths.toFloat())
                        val share = (1f - abs(at - i)).coerceAtLeast(0f)
                        alpha = (g * alphaPerGlow * visualSettings.glowIntensity).coerceIn(0f, 1f) * share
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    }
                    .drawBehind { drawText(word, color = Color.Transparent, shadow = shadow) },
            )
        }
    }
}

/** A line less out of focus than this, in pixels, is sharp. */
private const val LEAST_BLUR = 0.4f

/** Less than this of a glow is not to be seen. */
private const val LEAST_GLOW = 0.025f

/** How many widths the glow is drawn at round a word, where it hardly widens, and round a letter. */
private const val WORD_GLOW_WIDTHS = 2
private const val LETTER_GLOW_WIDTHS = 4

private const val LEAD_BASE_FONT_SP = 38.4f
private const val LEAD_BASE_LINE_HEIGHT_SP = 46f
private const val BG_BASE_FONT_SP = 28.8f
private const val BG_BASE_LINE_HEIGHT_SP = 35f

@Composable
private fun lyricTextStyle(isBackground: Boolean = false): TextStyle {
    val visualSettings = LocalLyricVisualSettings.current
    val baseSize = if (isBackground) BG_BASE_FONT_SP else LEAD_BASE_FONT_SP
    val baseLineHeight = if (isBackground) BG_BASE_LINE_HEIGHT_SP else LEAD_BASE_LINE_HEIGHT_SP
    return MaterialTheme.typography.headlineSmall.copy(
        fontWeight = if (isBackground) FontWeight.SemiBold else FontWeight.Black,
        fontSize = (baseSize * visualSettings.lyricsSize).sp,
        lineHeight = (baseLineHeight * visualSettings.lyricsSize).sp,
    )
}

@Composable
private fun KaraokePlainWord(
    word: LyricWord,
    piece: String,
    progressProvider: () -> Long,
    jumpPadding: Dp,
    isBackground: Boolean = false,
    isOppositeAligned: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val visualSettings = LocalLyricVisualSettings.current
    val style = lyricTextStyle(isBackground = isBackground)
    val anim = remember(word) {
        val now = progressProvider()
        val phase = phaseOf(now, word.startMs, word.endMs)
        val pct = progressOf(now, word.startMs, word.endMs)
        val at = when (phase) {
            0 -> 0f
            2 -> 1f
            else -> pct
        }
        GlyphAnimState(WordScaleSpline.at(at), WordYOffsetSpline.at(at)).apply {
            glow.floatValue = GlowSpline.at(at)
            gradient.floatValue = when (phase) {
                0 -> GRADIENT_REST
                2 -> 1f
                else -> GRADIENT_REST + 1.2f * pct
            }
        }
    }
    val progress by rememberUpdatedState(progressProvider)

    LaunchedEffect(word) {
        val springs = GlyphSprings(WordScaleSpline.at(0f), WordYOffsetSpline.at(0f), GlowSpline.at(0f))
        var first = true
        var last = 0L
        var shownAt = -1L
        while (true) {
            // With the song standing still and the springs settled there is
            // nothing to draw: no frame is asked for until it moves on.
            if (!first && progress() == shownAt && springs.rest()) {
                snapshotFlow { progress() }.first { it != shownAt }
                last = 0L
            }
            withFrameNanos { nanos ->
                val dt = if (last == 0L) 0f else ((nanos - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = nanos

                val now = progress()
                shownAt = now
                val pct = progressOf(now, word.startMs, word.endMs)
                val at = when (phaseOf(now, word.startMs, word.endMs)) {
                    0 -> 0f
                    2 -> 1f
                    else -> pct
                }
                springs.scale.setGoal(WordScaleSpline.at(at), first)
                springs.yOffset.setGoal(WordYOffsetSpline.at(at), first)
                springs.glow.setGoal(GlowSpline.at(at), first)

                anim.scale.floatValue = springs.scale.step(dt)
                anim.yOffset.floatValue = springs.yOffset.step(dt)
                anim.glow.floatValue = springs.glow.step(dt)
                anim.gradient.floatValue = when (phaseOf(now, word.startMs, word.endMs)) {
                    0 -> GRADIENT_REST
                    2 -> 1f
                    else -> GRADIENT_REST + 1.2f * pct
                }
                first = false
            }
        }
    }

    val text = remember(piece) { piece.trimEnd() }
    val hasTrailingSpace = piece.length > text.length

    Row(modifier = modifier.wrapContentWidth()) {
        if (text.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .overflowBounds(jumpPadding)
                    .graphicsLayer {
                        val baseSize = if (isBackground) BG_BASE_FONT_SP else LEAD_BASE_FONT_SP
                        val fontPx = (baseSize * visualSettings.lyricsSize).sp.toPx()
                        val strength = visualSettings.jumpStrength
                        val scaled = 1f + (anim.scale.floatValue - 1f) * strength
                        scaleX = scaled
                        scaleY = scaled
                        translationY = anim.yOffset.floatValue * fontPx * strength
                        transformOrigin = if (isOppositeAligned) TransformOrigin(1f, 0.5f) else TransformOrigin(0f, 0.5f)
                        clip = false
                    }
                    .padding(jumpPadding),
                contentAlignment = Alignment.Center,
            ) {
                GlowGlyphText(
                    text = text,
                    style = style,
                    anim = anim,
                    alphaPerGlow = if (isBackground) 0.25f else 0.35f,
                    blurBase = 4f,
                    blurPerGlow = 2f,
                    widths = WORD_GLOW_WIDTHS,
                )
                GradientGlyphText(text, style, anim, isBackground = isBackground)
            }
        }
        if (hasTrailingSpace || text.isEmpty()) {
            Text(
                text = if (text.isEmpty()) piece else " ",
                color = Color.Transparent,
                softWrap = false,
                style = style,
            )
        }
    }
}

@Composable
private fun KaraokeLetterGroup(
    word: LyricWord,
    charTimings: List<CharacterTiming>,
    progressProvider: () -> Long,
    jumpPadding: Dp,
    isBackground: Boolean = false,
    isOppositeAligned: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val visualSettings = LocalLyricVisualSettings.current
    val wordAnim = remember(word) {
        GlyphAnimState(WordScaleSpline.at(0f), WordYOffsetSpline.at(0f))
    }
    val letterAnims = remember(charTimings) {
        val now = progressProvider()
        charTimings.map { t ->
            val phase = if (t.isWhitespace) 0 else phaseOf(now, t.startMs, t.endMs)
            GlyphAnimState(LetterScaleSpline.at(0f), LetterYOffsetSpline.at(0f)).apply {
                gradient.floatValue = when (phase) {
                    0 -> GRADIENT_REST
                    2 -> 1f
                    else -> GRADIENT_REST + 1.2f * progressOf(now, t.startMs, t.endMs)
                }
            }
        }
    }
    val progress by rememberUpdatedState(progressProvider)

    LaunchedEffect(charTimings) {
        val wordSprings = GlyphSprings(WordScaleSpline.at(0f), WordYOffsetSpline.at(0f), GlowSpline.at(0f))
        val letterSprings = charTimings.map {
            GlyphSprings(LetterScaleSpline.at(0f), LetterYOffsetSpline.at(0f), GlowSpline.at(0f))
        }
        val restScale = LetterScaleSpline.at(0f)
        val restY = LetterYOffsetSpline.at(0f)
        val restGlow = GlowSpline.at(0f)
        var first = true
        var last = 0L
        var shownAt = -1L

        while (true) {
            // As for a whole word above.
            if (!first && progress() == shownAt && wordSprings.rest() && letterSprings.all { it.rest() }) {
                snapshotFlow { progress() }.first { it != shownAt }
                last = 0L
            }
            withFrameNanos { nanos ->
                val dt = if (last == 0L) 0f else ((nanos - last) / 1_000_000_000f).coerceAtMost(0.05f)
                last = nanos

                val now = progress()
                shownAt = now
                val wordPhase = phaseOf(now, word.startMs, word.endMs)
                val wordAt = when (wordPhase) {
                    0 -> 0f
                    2 -> 1f
                    else -> progressOf(now, word.startMs, word.endMs)
                }
                wordSprings.scale.setGoal(WordScaleSpline.at(wordAt), first)
                wordSprings.yOffset.setGoal(WordYOffsetSpline.at(wordAt), first)
                wordAnim.scale.floatValue = wordSprings.scale.step(dt)
                wordAnim.yOffset.floatValue = wordSprings.yOffset.step(dt)

                var activeIdx = -1
                var activePct = 0f
                if (wordPhase == 1) {
                    for (i in charTimings.indices) {
                        val t = charTimings[i]
                        if (!t.isWhitespace && phaseOf(now, t.startMs, t.endMs) == 1) {
                            activeIdx = i
                            activePct = progressOf(now, t.startMs, t.endMs)
                            break
                        }
                    }
                }

                for (k in charTimings.indices) {
                    val t = charTimings[k]
                    if (t.isWhitespace) continue

                    var tScale = restScale
                    var tY = restY
                    var tGlow = restGlow
                    var tGrad = GRADIENT_REST

                    when (wordPhase) {
                        0 -> Unit
                        2 -> {
                            tScale = LetterScaleSpline.at(1f)
                            tY = LetterYOffsetSpline.at(1f)
                            tGlow = GlowSpline.at(1f)
                            tGrad = 1f
                        }
                        else -> {
                            val letterPhase = phaseOf(now, t.startMs, t.endMs)
                            if (activeIdx != -1) {
                                val d = abs(k - activeIdx).toFloat()
                                val falloff = 1f / (1f + d.pow(2.8f))
                                val glowFalloff = 1f / (1f + d * 0.9f)
                                tScale = restScale + (LetterScaleSpline.at(activePct) - restScale) * falloff
                                tY = restY + (LetterYOffsetSpline.at(activePct) - restY) * falloff
                                tGlow = restGlow + (GlowSpline.at(activePct) - restGlow) * glowFalloff
                            }
                            if (letterPhase == 0) {
                                tScale = restScale
                                tY = restY
                                tGlow = restGlow
                            } else if (letterPhase == 2 && activeIdx == -1) {
                                tGlow = GlowSpline.at(SUNG_LETTER_GLOW)
                            }
                            tGrad = when (letterPhase) {
                                0 -> GRADIENT_REST
                                2 -> 1f
                                else -> if (k == activeIdx) {
                                    GRADIENT_REST + 1.2f * sin(activePct * (Math.PI.toFloat() / 2f))
                                } else {
                                    GRADIENT_REST
                                }
                            }
                        }
                    }

                    val springs = letterSprings[k]
                    springs.scale.setGoal(tScale, first)
                    springs.yOffset.setGoal(tY, first)
                    springs.glow.setGoal(tGlow, first)

                    val anim = letterAnims[k]
                    anim.scale.floatValue = springs.scale.step(dt)
                    anim.yOffset.floatValue = springs.yOffset.step(dt)
                    anim.glow.floatValue = springs.glow.step(dt)
                    anim.gradient.floatValue = tGrad
                }
                first = false
            }
        }
    }

    Row(
        modifier = modifier
            .wrapContentWidth()
            .overflowBounds(jumpPadding)
            .graphicsLayer {
                val baseSize = if (isBackground) BG_BASE_FONT_SP else LEAD_BASE_FONT_SP
                val fontPx = (baseSize * visualSettings.lyricsSize).sp.toPx()
                val strength = visualSettings.jumpStrength
                val scaled = 1f + (wordAnim.scale.floatValue - 1f) * strength
                scaleX = scaled
                scaleY = scaled
                translationY = wordAnim.yOffset.floatValue * fontPx * strength
                transformOrigin = if (isOppositeAligned) TransformOrigin(1f, 0.5f) else TransformOrigin(0f, 0.5f)
                clip = false
            }
            .padding(jumpPadding),
    ) {
        charTimings.forEachIndexed { index, timing ->
            KaraokeLetterItem(
                timing = timing,
                anim = letterAnims[index],
                isBackground = isBackground,
                isOppositeAligned = isOppositeAligned,
            )
        }
    }
}

@Composable
private fun KaraokeLetterItem(
    timing: CharacterTiming,
    anim: GlyphAnimState,
    isBackground: Boolean = false,
    isOppositeAligned: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val visualSettings = LocalLyricVisualSettings.current
    val style = lyricTextStyle(isBackground = isBackground)

    if (timing.isWhitespace) {
        Text(
            text = timing.text,
            color = Color.Transparent,
            softWrap = false,
            style = style,
        )
        return
    }

    val jumpPadding = (20.dp * visualSettings.jumpStrength).coerceAtLeast(12.dp)
    val text = timing.text

    Box(
        modifier = modifier
            .wrapContentWidth()
            .overflowBounds(jumpPadding)
            .graphicsLayer {
                val baseSize = if (isBackground) BG_BASE_FONT_SP else LEAD_BASE_FONT_SP
                val fontPx = (baseSize * visualSettings.lyricsSize).sp.toPx()
                val strength = visualSettings.jumpStrength
                val scaled = 1f + (anim.scale.floatValue - 1f) * strength
                scaleX = scaled
                scaleY = scaled
                translationY = anim.yOffset.floatValue * 2f * fontPx * strength
                transformOrigin = if (isOppositeAligned) TransformOrigin(1f, 0.85f) else TransformOrigin(0.5f, 0.85f)
                clip = false
            }
            .padding(jumpPadding),
        contentAlignment = Alignment.Center,
    ) {
        GlowGlyphText(
            text = text,
            style = style,
            anim = anim,
            alphaPerGlow = if (isBackground) 1.25f else 1.85f,
            blurBase = 4f,
            blurPerGlow = 12f,
            widths = LETTER_GLOW_WIDTHS,
        )
        GradientGlyphText(text, style, anim, isBackground = isBackground)
    }
}
