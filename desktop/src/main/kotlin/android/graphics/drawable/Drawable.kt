package android.graphics.drawable

open class Drawable {
    open val intrinsicWidth: Int get() = -1
    open val intrinsicHeight: Int get() = -1
}

class BitmapDrawable(val bitmap: android.graphics.Bitmap) : Drawable() {
    constructor(resources: Any?, bitmap: android.graphics.Bitmap) : this(bitmap)

    override val intrinsicWidth: Int get() = bitmap.width
    override val intrinsicHeight: Int get() = bitmap.height
}
