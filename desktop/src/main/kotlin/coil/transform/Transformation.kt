package coil.transform

interface Transformation {
    val cacheKey: String
    suspend fun transform(input: android.graphics.Bitmap, size: coil.size.Size): android.graphics.Bitmap
}
