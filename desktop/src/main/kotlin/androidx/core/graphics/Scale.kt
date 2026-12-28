package androidx.core.graphics

import android.graphics.Bitmap

fun Bitmap.scale(width: Int, height: Int): Bitmap = Bitmap.createScaledBitmap(this, width, height, true)
