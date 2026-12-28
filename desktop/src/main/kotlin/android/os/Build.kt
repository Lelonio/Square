package android.os

/** Answers the ported screens' version checks as a current phone would. */
object Build {
    val MANUFACTURER: String? = null
    val MODEL: String = "Windows PC"
    val HARDWARE: String = "pc"
    val SOC_MODEL: String = "pc"
    object VERSION {
        const val SDK_INT = 35
        const val MEDIA_PERFORMANCE_CLASS = 35
    }

    object VERSION_CODES {
        const val O = 26
        const val P = 28
        const val Q = 29
        const val R = 30
        const val S = 31
        const val TIRAMISU = 33
        const val UPSIDE_DOWN_CAKE = 34
    }
}
