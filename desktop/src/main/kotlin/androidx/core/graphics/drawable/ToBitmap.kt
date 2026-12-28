package androidx.core.graphics.drawable

fun android.graphics.drawable.Drawable.toBitmap(): android.graphics.Bitmap =
    (this as android.graphics.drawable.BitmapDrawable).bitmap
