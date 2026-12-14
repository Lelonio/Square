package dev.lelonio.square.ui.perf

import android.app.Activity
import android.os.Build
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * What a mid-range phone gives up while a heavy animation runs.
 *
 * The glass, above all: every pane records the screen behind it and runs a
 * chain of shaders over the recording on every frame, and on a Snapdragon 7s
 * Gen 3 that alone took longer than a 120 Hz frame. While the player or a page
 * is moving, the panes are drawn as the plain film instead ([glassLite]), and
 * the glass comes back once they stand still. Taking the glass away was tried
 * against holding the screen at 60 Hz: the first made the movement smooth at
 * 120, the second did nothing anyone could feel, and is off unless switched on
 * from adb in a dev build.
 *
 * Holds the screen at 60 Hz while a heavy animation runs, when [enabled].
 *
 * At 120 Hz such a phone has 8 ms a frame and the glass alone takes longer, so
 * an opening page or the player growing came out at forty-odd frames a second,
 * unevenly. At 60 Hz every frame fits, and an even 60 looks smoother than an
 * uneven 120. The rest of the time, scrolling included, the screen runs at
 * whatever the phone chooses.
 */
object FrameRate {
    private const val HELD_HZ = 60f

    private var window: WeakReference<Activity>? = null
    private val holders = HashSet<String>()
    private var applied = false

    /** Off from adb in dev builds, to compare; see SquareApplication. */
    @Volatile
    var enabled = false
        set(value) {
            field = value
            applied = !value
            apply()
        }

    /** Whether the plain film stands in for glass while things move; off, see SquareApplication. */
    var liteEnabled by androidx.compose.runtime.mutableStateOf(false)

    /** Dev builds: a diagnosis switch, from adb; see SquareApplication. */
    var diag by androidx.compose.runtime.mutableStateOf("")

    /**
     * Bumped whenever a backdrop starts or stops showing a picture; see
     * FreezeBackdrop. A held pane takes its capture again once when it
     * changes, and while [stills] is above nothing it does not refresh its
     * hold at all: the picture is already what it will show at the end.
     */
    // State, read while the panes draw: a change has them draw again, which
    // is when they take the picture or let it go.
    var stillsGeneration by androidx.compose.runtime.mutableIntStateOf(0)
    var stills by androidx.compose.runtime.mutableIntStateOf(0)

    /** Pages and the player's room kept as one picture while the player moves. */
    var cacheLayers by androidx.compose.runtime.mutableStateOf(true)

    /** The player kept made while it is shut, on a mid-range phone; see NowPlayingSheet. */
    var keepPlayer by androidx.compose.runtime.mutableStateOf(true)

    /** Whether held glass is drawn as a picture of itself while pages travel. */
    var pagePicturesEnabled by androidx.compose.runtime.mutableStateOf(false)

    /**
     * True while a page travels on a mid-range phone, read where glass is made:
     * it is made at a lower resolution for the length of the travel.
     */
    var pageTravel by androidx.compose.runtime.mutableStateOf(false)

    /** The resolution glass is made at while a page travels; 1 turns it off. */
    var travelScale by androidx.compose.runtime.mutableFloatStateOf(1f)

    /** True while a page travels on a mid-range phone; see PageMorph. */
    @Volatile
    var pagePictures = false

    /** Dev builds: MixAurora's light stands still when off; see SquareApplication. */
    var auroraMoving by androidx.compose.runtime.mutableStateOf(true)

    /** The player's opening glass made once and cut down; see CachedMorphPane. */
    var cachedMorphPane by androidx.compose.runtime.mutableStateOf(true)

    /** Dev builds: every pane holds its capture; see liquidGlass. */
    var freezeAll by androidx.compose.runtime.mutableStateOf(false)

    /** Whether glass is drawn as the plain film for now; read by liquidGlass. */
    var glassLite by androidx.compose.runtime.mutableStateOf(false)
        private set

    fun attach(activity: Activity) {
        window = WeakReference(activity)
        applied = false
        apply()
    }

    /** [key] needs the screen held, or no longer does. Main thread. */
    fun hold(key: String, on: Boolean) {
        if (!DeviceTier.midRange) return
        val changed = if (on) holders.add(key) else holders.remove(key)
        if (!changed) return
        glassLite = holders.isNotEmpty()
        apply()
    }

    private fun apply() {
        val activity = window?.get() ?: return
        val want = enabled && holders.isNotEmpty()
        if (want == applied) return
        applied = want
        val win = activity.window ?: return
        val attrs = win.attributes
        attrs.preferredDisplayModeId = if (want) modeAt(activity.display(), HELD_HZ) else 0
        win.attributes = attrs
    }

    @Suppress("DEPRECATION")
    private fun Activity.display(): Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay

    /** The mode at [hz] with the current resolution, or 0 for none. */
    private fun modeAt(display: Display?, hz: Float): Int {
        display ?: return 0
        val now = display.mode
        return display.supportedModes
            .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
            .minByOrNull { abs(it.refreshRate - hz) }
            ?.takeIf { abs(it.refreshRate - hz) < 1f }
            ?.modeId ?: 0
    }
}
