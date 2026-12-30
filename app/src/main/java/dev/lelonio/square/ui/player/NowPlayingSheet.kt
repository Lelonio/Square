package dev.lelonio.square.ui.player

import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.offset
import dev.lelonio.square.ui.glass.LocalGlassFrozen
import android.content.res.Configuration
import android.os.Build
import android.view.RoundedCorner
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.first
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
    /** The listener's switch for the glass on the player; see [LocalGlassEnabled]. */
    glass: Boolean = true,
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
    val expandedVisible by remember { derivedStateOf { progress.value > 0.001f } }

    // Kept made while shut, once it has been: every opening after that only
    // moves it. On a mid-range phone, where making the whole player held the
    // first frame of its opening for a fifth of a second and the touch seemed
    // not to have been heard, it is made before anyone opens it. Shut, its
    // layer is at nothing and not drawn at all, and nothing in it carries on;
    // see PlayerScreen. Not on its side, where the lyrics are on the page
    // itself.
    var made by remember { mutableStateOf(false) }
    // Not as the app opens, though, with everything else to make: made
    // once the app is left alone for a moment, since making it holds a
    // few frames wherever it falls. Opened before that, it is made then,
    // as on any other phone.
    if (dev.lelonio.square.ui.perf.DeviceTier.midRange) {
        LaunchedEffect(Unit) {
            androidx.compose.runtime.withFrameNanos { }
            kotlinx.coroutines.delay(PLAYER_WARM_AFTER_MS)
            dev.lelonio.square.ui.perf.LastTouch.awaitQuiet(PLAYER_WARM_QUIET_MS)
            androidx.compose.runtime.snapshotFlow { dev.lelonio.square.ui.PageMorph.moving() }.first { !it }
            made = true
        }
    }
    val upright = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    val keep = made && upright && dev.lelonio.square.ui.perf.FrameRate.keepPlayer
    // Elsewhere it goes a moment after it has shut, and not in the frame it
    // does: taking all of it apart is more than a frame's work, and it was
    // done in the last one of the movement.
    var lingers by remember { mutableStateOf(false) }
    LaunchedEffect(expandedVisible) {
        if (expandedVisible) made = true
        if (!expandedVisible) kotlinx.coroutines.delay(LINGER_MS)
        lingers = expandedVisible
    }

    // True only once it is open; see LocalGlassEnabled. Not while it is shut
    // either: a clip would start again where nobody sees it, and the first
    // frame of the next opening had to take it all back.
    val settled by remember { derivedStateOf { progress.value >= AT_REST } }
    // The same, asked while a frame is drawn: every pane on the player holds
    // its capture for the length of the travel; see LocalGlassHeldWhileMoving.
    val travelling: () -> Boolean = remember(progress) {
        { progress.value > 0.001f && progress.value < AT_REST }
    }
    val pageFrozen = LocalGlassFrozen.current
    val glassHeld: () -> Boolean = remember(pageFrozen, travelling) {
        { travelling() || pageFrozen() }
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
        if (expandedVisible || lingers || keep) {
            Box(
                Modifier
                    .fillMaxSize()
                    // Kept made while shut, it is also kept out of reach: put
                    // far off the screen, where no touch can find it. Read
                    // while placing, so it costs a placing and no more.
                    .offset {
                        if (progress.value <= 0.001f) IntOffset(0, 100_000) else IntOffset.Zero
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
                                // One picture for the way, on a phone that cannot
                                // draw the player's room afresh on every frame:
                                // it does not change while it travels, and only
                                // its place and its strength do. See FrameRate.
                                compositingStrategy = if (
                                    dev.lelonio.square.ui.perf.DeviceTier.midRange &&
                                    dev.lelonio.square.ui.perf.FrameRate.cacheLayers &&
                                    progress.value < 0.999f
                                ) {
                                    CompositingStrategy.Offscreen
                                } else if (PlayerMorph.roomHidden()) {
                                    // Nothing in it to be drawn; see roomHidden.
                                    CompositingStrategy.ModulateAlpha
                                } else {
                                    CompositingStrategy.Auto
                                }
                                // Never quite nothing: a layer at nothing is
                                // not drawn, and the glass would see nothing.
                                alpha = PlayerMorph.ground().coerceAtLeast(HARDLY)
                            },
                    ) {
                        background()
                    }
                    androidx.compose.runtime.CompositionLocalProvider(
                        LocalGlassEnabled provides (glass && settled),
                        LocalPlayerSettled provides settled,
                        LocalGlassFrozen provides glassHeld,
                    ) {
                        expandedContent()
                    }
                }
                // The pill's title and buttons, riding the top of the opening
                // as they leave.
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = PlayerMorph.wordsAlpha()
                            // One layer in it, drawn faint, and not a buffer
                            // of the whole window made for it.
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        }
                        .drawBehind { drawPillWords(progress.value.coerceIn(0f, 1f)) },
                )
            }
        }
    }
}

/** From here on the player counts as open, swinging about or not. */
private const val AT_REST = 0.985f

/** How long the player is left as it was after it has shut. */
internal const val LINGER_MS = 250L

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

/** How long after the app's first frame a player kept made while shut is made; see NowPlayingSheet. */
private const val PLAYER_WARM_AFTER_MS = 2_000L

/** And how long the app has to have gone untouched by then: a fling, and the frames after it. */
private const val PLAYER_WARM_QUIET_MS = 1_500L
