package android.app

class ActivityManager {
    val isLowRamDevice = false
}

class Activity : android.content.Context() {
    val window: Any = Any()
    val isChangingConfigurations = false
    fun recreate() = Unit
}
