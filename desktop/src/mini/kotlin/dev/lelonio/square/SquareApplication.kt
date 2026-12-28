package dev.lelonio.square

class Preferences {
    val systemFont = kotlinx.coroutines.flow.MutableStateFlow(false)
    val pureBlack = kotlinx.coroutines.flow.MutableStateFlow(false)
    val themeMode =
        kotlinx.coroutines.flow.MutableStateFlow(dev.lelonio.square.data.PreferencesStore.ThemeMode.DARK)
}

/** What the shared files ask the Android application object for. */
class SquareApplication : android.content.Context() {
    val preferences = Preferences()
}
