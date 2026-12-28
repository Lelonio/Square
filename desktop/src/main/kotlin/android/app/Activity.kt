package android.app

class ActivityManager {
    val isLowRamDevice = false
}

/** Stands for the window, which some screens ask their view for. */
class Activity(private val application: android.content.Context? = null) : android.content.Context() {
    override val applicationContext: android.content.Context get() = application ?: this
    val window: Any = Any()
    val isChangingConfigurations = false
    fun recreate() = Unit
}
