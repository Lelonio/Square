package dev.lelonio.square.ui.perf

import android.os.Build

/**
 * Whether this phone is one the glass was not drawn for.
 *
 * Every glass surface records the screen behind it and runs a chain of shaders
 * over the recording, on every frame something under it moves. A flagship's GPU
 * does that inside a 120 Hz frame; a mid-range one, such as the Snapdragon 7s
 * Gen 3, takes twelve to twenty milliseconds and drops every other frame of an
 * animation. On those phones the parts of the material nobody can tell apart
 * at a glance are left out, and the heaviest animations run at 60 Hz, where
 * they fit, instead of stuttering at 120.
 *
 * Told from the chip by name: Android has a performance class for this, but
 * few phones declare one. A chip not recognised as a flagship's counts as
 * mid-range, which costs a flagship nobody has heard of only the frost.
 */
object DeviceTier {
    val midRange: Boolean by lazy { forced() ?: !flagship() }

    /**
     * Dev builds: the tier forced from adb, to measure one phone as the other,
     * from the app's next start: `setprop debug.square.tier mid` or `high`.
     */
    private fun forced(): Boolean? {
        if (!dev.lelonio.square.BuildConfig.GLASS_FLAGS) return null
        return when (prop("debug.square.tier")) {
            "mid" -> true
            "high" -> false
            else -> null
        }
    }

    /** A system property set from adb, for dev builds to be tried with. */
    private fun prop(name: String): String? = runCatching {
        Runtime.getRuntime().exec(arrayOf("getprop", name)).inputStream.bufferedReader().use { it.readText().trim() }
    }.getOrNull()

    private fun flagship(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            Build.VERSION.MEDIA_PERFORMANCE_CLASS >= Build.VERSION_CODES.TIRAMISU
        ) {
            return true
        }
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else Build.HARDWARE
        val model = soc.orEmpty().uppercase()
        return FLAGSHIP_PREFIXES.any { model.startsWith(it) } ||
            // Older Snapdragons report their platform rather than the part.
            model in setOf("KONA", "LAHAINA", "TARO", "KALAMA", "PINEAPPLE", "SUN", "CANOE")
    }

    /**
     * Snapdragon 8 series, Dimensity 9000 and later, Google's Tensor, and
     * Samsung's Exynos 2200 and later.
     */
    private val FLAGSHIP_PREFIXES = listOf(
        "SM8", "MT6983", "MT6985", "MT6989", "MT6991", "MT6993",
        "GS1", "GS2", "GS3", "GS4", "GS5", "TENSOR", "ZUMA",
        "S5E9925", "S5E9935", "S5E9945", "S5E9955", "S5E9965",
    )
}
