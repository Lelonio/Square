/*
 * Whether a finger is on the system's back gesture.
 *
 * The animation a gesture seeks cannot tell that from one running by itself, so
 * it is noted where the system hands the gesture to the app: the callbacks
 * registered for back are passed on through here.
 */

package dev.lelonio.square.ui

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.window.BackEvent
import android.window.OnBackAnimationCallback
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

object BackGesture {
    /** True while a gesture is drawing something back, and while it gives up. */
    var under by mutableStateOf(false)
        internal set

    /** How many pages that open out of a cover are up; see PageMorph. */
    internal var pages = 0

    /**
     * How much of the way such a page's transition a gesture may draw.
     *
     * Drawn to the end, nothing was left of it to play on letting go, and the
     * page simply vanished.
     */
    internal const val CLOCK_SHARE = 0.5f

    /** Set by a page still gliding home behind a gesture that was given up. */
    internal var pageOut = false

    /** Has the activity's back callbacks registered through the watch below. */
    fun watch(activity: ComponentActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        // Asked for first: the activity puts its own dispatcher to it on create,
        // from an observer added when it is first asked for, which would otherwise
        // come after this one and undo it.
        val dispatcher = activity.onBackPressedDispatcher
        leaveProgressToSystem(activity)
        activity.lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                // After the activity has given its dispatcher the window's own.
                if (event == Lifecycle.Event.ON_CREATE) {
                    dispatcher.setOnBackInvokedDispatcher(
                        Watching(activity.onBackInvokedDispatcher),
                    )
                }
            },
        )
    }
}

/**
 * Has the system count how far a gesture has come, not the window.
 *
 * A window is marked when it is made as counting for itself, from the finger's
 * movement. Where the phone keeps an edge swipe from the app it has nothing to
 * count from, and every gesture stays at the start. Writing the window's
 * settings again drops the mark. Without this it worked only once they had
 * changed for some other reason, such as after leaving the app and returning.
 */
private fun leaveProgressToSystem(activity: ComponentActivity) {
    val window = activity.window
    window.decorView.post { window.attributes = window.attributes }
}

/** How long a given-up gesture's page takes to be back, at most. */
private const val HOLD_MS = 1300L

/** How long after that the gesture still counts as under the finger. */
private const val GIVEN_UP_MS = 600L

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private class Watching(private val real: OnBackInvokedDispatcher) : OnBackInvokedDispatcher {
    private val passed = HashMap<OnBackInvokedCallback, OnBackInvokedCallback>()
    private val handler = Handler(Looper.getMainLooper())
    private val done = Runnable { BackGesture.under = false }

    /** A given-up gesture not yet passed on; see [giveUp]. */
    private var held: Runnable? = null

    /**
     * Passes a given-up gesture on once the page is home.
     *
     * The navigation ends its transition as soon as it hears of it, and a page
     * gliding softly after the finger is then still on its way: it jumped the
     * rest.
     */
    private fun giveUp(callback: OnBackAnimationCallback) {
        val since = SystemClock.uptimeMillis()
        val pass = object : Runnable {
            override fun run() {
                if (BackGesture.pageOut && SystemClock.uptimeMillis() - since < HOLD_MS) {
                    handler.postDelayed(this, 16L)
                    return
                }
                held = null
                handler.postDelayed(done, GIVEN_UP_MS)
                callback.onBackCancelled()
            }
        }
        held = pass
        handler.post(pass)
    }

    /** Passes a held gesture on at once, before anything that follows it. */
    private fun flush() {
        val pass = held ?: return
        handler.removeCallbacks(pass)
        BackGesture.pageOut = false
        pass.run()
    }

    override fun registerOnBackInvokedCallback(priority: Int, callback: OnBackInvokedCallback) {
        val watched = if (callback is OnBackAnimationCallback) watched(callback) else callback
        passed[callback] = watched
        real.registerOnBackInvokedCallback(priority, watched)
    }

    override fun unregisterOnBackInvokedCallback(callback: OnBackInvokedCallback) {
        real.unregisterOnBackInvokedCallback(passed.remove(callback) ?: callback)
    }

    private fun watched(callback: OnBackAnimationCallback) = object : OnBackAnimationCallback {
        /**
         * Whether this gesture is drawn along. With pages switched back to how
         * they moved before, it is not: they are told of it only once the finger
         * lets go, as they were.
         */
        private var followed = true

        override fun onBackStarted(backEvent: BackEvent) {
            followed = PageMorph.enabled
            if (!followed) return
            flush()
            handler.removeCallbacks(done)
            BackGesture.under = true
            callback.onBackStarted(backEvent)
        }

        override fun onBackProgressed(backEvent: BackEvent) {
            if (!followed) return
            callback.onBackProgressed(
                if (BackGesture.pages > 0) {
                    BackEvent(
                        backEvent.touchX,
                        backEvent.touchY,
                        backEvent.progress * BackGesture.CLOCK_SHARE,
                        backEvent.swipeEdge,
                    )
                } else {
                    backEvent
                },
            )
        }

        override fun onBackCancelled() {
            if (!followed) return
            giveUp(callback)
        }

        override fun onBackInvoked() {
            flush()
            BackGesture.under = false
            callback.onBackInvoked()
        }
    }
}
