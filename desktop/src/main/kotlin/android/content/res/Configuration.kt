package android.content.res

class Configuration(other: Configuration? = null) {
    var uiMode: Int = other?.uiMode ?: UI_MODE_NIGHT_YES

    companion object {
        const val UI_MODE_NIGHT_MASK = 0x30
        const val UI_MODE_NIGHT_NO = 0x10
        const val UI_MODE_NIGHT_YES = 0x20
    }
}
