package android.provider

object Settings {
    const val ACTION_APPLICATION_DETAILS_SETTINGS = "android.settings.APPLICATION_DETAILS_SETTINGS"
    const val ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS = "android.settings.IGNORE_BATTERY_OPTIMIZATION_SETTINGS"
    const val ACTION_APP_OPEN_BY_DEFAULT_SETTINGS = "android.settings.APP_OPEN_BY_DEFAULT_SETTINGS"

    object Global {
        /** The computer's name, which is what "device name" means here. */
        @JvmStatic
        fun getString(resolver: android.content.ContentResolver, name: String): String? =
            if (name == "device_name") System.getenv("COMPUTERNAME") else null
    }
}
