package dev.lelonio.square.ui.perf

import androidx.compose.runtime.Composable

/** The phone app's switches for its screen's refresh rate and for drawing less on weak phones. */
object FrameRate {
    var enabled = false
    var liteEnabled = false
    var diag = ""
    var stillsGeneration = 0
    var stills = 0
    var cacheLayers = true
    var keepPlayer = true
    var pagePicturesEnabled = false
    var pageTravel = false
    var travelScale = 1f
    var pagePictures = false
    var auroraMoving = true
    var cachedMorphPane = true
    var freezeAll = false
    var glassLite = false

    fun hold(key: String, on: Boolean) = Unit
}

@Composable
fun FreezeBackdrop(backdrop: Any?, key: Any? = null, progress: () -> Float = { 0f }, name: String = "") = Unit
