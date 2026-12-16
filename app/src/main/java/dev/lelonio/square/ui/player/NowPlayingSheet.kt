package dev.lelonio.square.ui.player

import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import dev.lelonio.square.ui.glass.LocalGlassFrozen
import android.os.Build
import android.view.RoundedCorner
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.launch

/**
 * The now-playing bar and the player, as one surface.
 *
 * The previous version made the player a navigation destination and tried to
 * animate between the two. That can only ever cross-fade: they are separate
 * screens, both on stage at once, and no amount of shared-element work hides
 * that the bar and the player are two different things pretending to be one.
 *
 * They still are, in the sense that matters: one `progress` value owns both, so
 * the bar and the player are two views of a single state rather than two screens
 * taking turns.
 *
 * How that value is spent went through a growing container — the bar's height
 * stretched up to the window's, with the player already laid out full size
 * inside it. It looked right and it was never quite smooth: resizing that
 * container re-ran a layout pass over a screen holding a video surface and
 * several pieces of live glass, sixty times a second, and deferring every state
 * read only moved the cost around.
 *
 * So the player is never measured or laid out on the way. It is full size from
 * the first frame, and the mini player's pill opens onto it: a clip growing to
 * the screen with the player carried up inside, its cover flying from the
 * pill's thumbnail; see PlayerMorph.
 *
 * The same value is what a drag writes to, which is why dragging down works at
 * any point and can be released anywhere: expansion is a position, not an event.
 *
 * There is no collapsed half any more. There used to be one — a bar the width of
 * the screen, carrying what was playing and the drag that opened the player — and
 * once the tab bar grew its own now-playing pill it stayed behind as an empty
 * strip: invisible, sixty-odd dp tall, sitting across the bottom of every page
 * and still listening for a vertical drag. An upward swipe over the last of a
 * list opened the player, from a thing nobody could see. What opens it now is the
 * pill itself, which is where what is playing actually is.
 *
 * @param progress 0 while collapsed, 1 while expanded. Hoisted because the tab
 *   bar has to fade out against it.
 */
@Composable
fun NowPlayingSheet(
    progress: Animatable<Float, *>,
    /**
     * Drawn under the player, fading in with it.
     *
     * The player used to be a destination stacked over the app's own backdrop
     * and so had no background of its own. As a sheet it sits *above* the page,
     * so without this the home screen showed through every track that has no
     * Canvas to cover it.
     */
    background: @Composable () -> Unit,
    expandedContent: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()

    // Nothing here reads `progress.value` during composition, and that is the
    // whole performance story of this file.
    //
    // Reading it in the composable body recomposed the sheet — and with it the
    // entire player and the bar — on every frame of the travel, which measured
    // at a 97ms median frame and a 250ms worst case. Read from inside a layout
    // or a graphicsLayer block instead, the same value only re-measures or
    // re-draws, which is two phases cheaper.
    //
    // These two are derived rather than read directly so a recomposition
    // happens when the answer *changes*, not when the number does.
    val expandedState = remember { derivedStateOf { progress.value > 0.001f } }
    val expandedVisible by expandedState

    // True only at the two ends of the travel; see LocalGlassEnabled.
    val settled by remember {
        derivedStateOf { progress.value <= 0.001f || progress.value >= AT_REST }
    }
    // Derived boolean so draw-phase glass observers only wake at start and end
    // of the travel instead of invalidating every DrawBackdropNode every frame.
    val isTravellingState = remember(progress) {
        derivedStateOf { progress.value > PILL_UNTIL && progress.value < AT_REST }
    }
    val travelling: () -> Boolean = remember(isTravellingState) {
        { isTravellingState.value }
    }
    val pageFrozen = LocalGlassFrozen.current
    // The page's own hold only while the player is the pill over it. The page
    // is held for as long as the player covers it, which is right for the
    // page; taken up here as well, it held the open player's glass for good,
    // the buttons keeping the picture of whatever was behind them when it
    // opened, through a change of tab, of song, and every frame of a Canvas.
    val glassHeld: () -> Boolean = remember(pageFrozen, travelling) {
        { travelling() || (pageFrozen() && progress.value <= PILL_UNTIL) }
    }

    val host = LocalView.current
    SideEffect {
        PlayerMorph.progress = { progress.value }
        // What the window's corners are rounded to, so that the player on its
        // way, or held by a finger, is rounded as the phone itself is.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PlayerMorph.screenCorner = host.rootWindowInsets
                ?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)
                ?.radius?.toFloat() ?: 0f
        }
    }

    Box(Modifier.fillMaxSize()) {
        // The same motion the tap and the arrow use, so that Back is no
        // different from either; see PlayerMotion.
        fun settle(target: Float) {
            scope.launch {
                progress.animateTo(
                    target,
                    PlayerMotion,
                )
            }
        }

        BackHandler(enabled = expandedVisible) { settle(0f) }

        // The player, full size from the first frame to the last. Nothing about
        // the travel touches measure or layout any more: the growing container
        // that used to drive it re-ran a layout pass on the whole player every
        // frame, and no amount of deferring state reads makes that free on a
        // screen with a video surface and a stack of glass in it. What grows out
        // of the pill is only an outline clipping one layer, with the player
        // carried up inside it on another, both on the render thread.
        // Kept made while shut, on a phone where making the whole player on
        // the first frame of its opening held that frame for a fifth of a
        // second: the touch seemed not to have been heard. Shut, its layer is
        // at nothing and not drawn at all.
        val keep = dev.lelonio.square.ui.perf.FrameRate.keepPlayer
        if (expandedVisible || keep) {
            Box(
                Modifier
                    .fillMaxSize()
                    // Skip drawing entirely while shut so HWUI doesn't keep or flush
                    // the composed player's glass Offscreen layers while browsing.
                    .drawWithContent {
                        if (expandedState.value) drawContent()
                    }
                    // Kept made while shut, it is also kept out of reach: put
                    // far off the screen, where no touch can find it. Reads the
                    // derived boolean so placement only runs on open/close, not
                    // every frame of the animation.
                    .offset {
                        if (!expandedState.value) IntOffset(0, 100_000) else IntOffset.Zero
                    }
                    .graphicsLayer {
                        val f = progress.value.coerceIn(0f, 1f)
                        val pill = PlayerMorph.pill
                        // Whole where there is a pill to grow from: what
                        // fades is inside, each thing in its own time.
                        // Too faint to see while it is only being made ready:
                        // the pill is still the one on show.
                        alpha = when {
                            f <= 0.001f -> 0f
                            pill == null -> f
                            f <= PILL_UNTIL -> HARDLY
                            else -> 1f
                        }
                        // Cut to the last: the corners are the screen's own by
                        // then, and dropping them any sooner shows.
                        if (pill != null && f < 0.999f) {
                            fun towards(from: Float, to: Float) = from + (to - from) * f
                            shape = MorphShape(
                                rect = Rect(
                                    towards(pill.left, 0f),
                                    towards(pill.top, 0f),
                                    towards(pill.right, size.width),
                                    towards(pill.bottom, size.height),
                                ),
                                radius = towards(pill.height / 2f, PlayerMorph.corner(this)),
                            )
                            clip = true
                        } else {
                            shape = RectangleShape
                            clip = false
                        }
                        // Modulated rather than composited: the default draws
                        // the whole subtree into an offscreen buffer the size of
                        // the window before applying alpha, every frame.
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                    },
            ) {
                MorphPane()
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // The player's top rides the top of the opening, so
                            // what shows through it first is the head of the
                            // player rather than whichever controls happen to
                            // lie behind the pill.
                            val f = progress.value.coerceIn(0f, 1f)
                            val from = PlayerMorph.pill?.top ?: (size.height * ENTER_TRAVEL)
                            translationY = from * (1f - f)
                        },
                ) {
                    // A plain ground coming on over the pill's glass, and the
                    // player's own blurred one with it, drawn stuck to the
                    // flying cover; see withGround.
                    //
                    // Only drawn so: laid out it travels with what is on it,
                    // which is where the player's glass looks for it. That
                    // glass holds what it first saw for the whole way, and
                    // looking at a ground left behind it saw past the foot of
                    // the screen, which is black.
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawBehind {
                                if (PlayerMorph.pill == null) return@drawBehind
                                if (PlayerMorph.ground() <= 0f) return@drawBehind
                                drawRect(PlayerMorph.tone, alpha = PlayerMorph.ground())
                            },
                    )
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawWithContent {
                                withGround { this@drawWithContent.drawContent() }
                            }
                            .graphicsLayer {
                                if (PlayerMorph.pill == null) return@graphicsLayer
                                // Never quite nothing: a layer at nothing is
                                // not drawn, and the glass would see nothing.
                                alpha = PlayerMorph.ground().coerceAtLeast(HARDLY)
                            },
                    ) {
                        background()
                    }
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalGlassEnabled provides settled,
                        LocalPlayerSettled provides settled,
                        LocalGlassFrozen provides glassHeld,
                        dev.lelonio.square.ui.glass.LocalGlassHeldWhileMoving provides travelling,
                    ) {
                        expandedContent()
                    }
                }
                // The pill's title and buttons, riding the top of the opening
                // as they leave.
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = PlayerMorph.wordsAlpha() }
                        .drawBehind { drawPillWords(progress.value.coerceIn(0f, 1f)) },
                )
            }
        }
    }
}

/** From here on the player counts as open, swinging about or not. */
private const val AT_REST = 0.985f

/** Too faint to be seen, and enough to be drawn. */
private const val HARDLY = 0.004f

/**
 * How far below its place the player starts where there is no pill to grow out
 * of, as a fraction of its height.
 */
private const val ENTER_TRAVEL = 0.06f

/**
 * The player's light mode: on while the karaoke or the a cappella is, which
 * keep the GPU busy separating the voices. Nothing the listener set changes;
 * the motion that costs is left out until they are off again: no Canvas (the
 * cover instead), and the lyrics on the classic page, without blur or glow.
 */
@androidx.compose.runtime.Composable
internal fun rememberLightPlayer(): Boolean {
    val karaoke by dev.lelonio.square.playback.AudioEffects.karaoke
        .collectAsStateWithLifecycle()
    val acapella by dev.lelonio.square.playback.AudioEffects.acapella
        .collectAsStateWithLifecycle()
    return karaoke > 0f || acapella > 0f
}
