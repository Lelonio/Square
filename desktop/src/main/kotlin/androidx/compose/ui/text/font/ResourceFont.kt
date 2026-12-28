package androidx.compose.ui.text.font

import androidx.compose.ui.text.ExperimentalTextApi

/** The Android `Font(R.font.x)` call, reading the same file from the app's resources. */
@OptIn(ExperimentalTextApi::class)
fun Font(
    resId: Int,
    weight: FontWeight = FontWeight.Normal,
    variationSettings: FontVariation.Settings = FontVariation.Settings(),
): Font {
    val name = if (resId == dev.lelonio.square.R.font.inter) "inter" else "instrument_serif"
    val bytes = object {}.javaClass.getResourceAsStream("/$name.ttf")!!.use { it.readBytes() }
    return androidx.compose.ui.text.platform.Font(
        "$name-${weight.weight}", bytes, weight, FontStyle.Normal, variationSettings,
    )
}
