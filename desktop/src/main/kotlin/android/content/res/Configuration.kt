package android.content.res

class Configuration(other: Configuration? = null) {
    val locales = android.os.LocaleList(java.util.Locale.getDefault())
    var uiMode: Int = other?.uiMode ?: UI_MODE_NIGHT_YES
    var orientation: Int = other?.orientation ?: ORIENTATION_PORTRAIT
    var screenWidthDp: Int = other?.screenWidthDp ?: 420
    var screenHeightDp: Int = other?.screenHeightDp ?: 880

    companion object {
        const val ORIENTATION_PORTRAIT = 1
        const val ORIENTATION_LANDSCAPE = 2
        const val UI_MODE_NIGHT_MASK = 0x30
        const val UI_MODE_NIGHT_NO = 0x10
        const val UI_MODE_NIGHT_YES = 0x20
    }
}
