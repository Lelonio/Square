package android.view

/** Video surfaces the media library names in its signatures. The desktop draws no video. */
open class Surface
open class SurfaceHolder
open class View(val context: Any? = null) {
    var keepScreenOn = false
    val isInEditMode = false
    val rootWindowInsets: WindowInsets? = null
    val width = 0
    val height = 0
}
open class SurfaceView(context: Any? = null) : View(context)
open class TextureView(context: Any? = null) : View(context) {
    val isAvailable = false
}
