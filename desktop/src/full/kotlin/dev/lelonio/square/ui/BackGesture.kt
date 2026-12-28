package dev.lelonio.square.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Android's swipe back has no counterpart on Windows: nothing is ever part way. */
object BackGesture {
    var under by mutableStateOf(false)
        internal set
    internal var pages = 0
    internal const val CLOCK_SHARE = 0.5f
    internal var pageOut = false
}
