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
    /**
     * Whether this device runs an Imagination PowerVR GPU (such as the Pixel 10
     * series' Tensor G5 / PowerVR DXT-48-1536), where multi-pass AGSL blurs,
     * software bilinear taps, and full-density (~3.5x) runtime shaders cause
     * frame drops compared to Adreno/Mali flagships.
     */
    val isPowerVr: Boolean by lazy { forcedPowerVr() ?: detectPowerVr() }

    val midRange: Boolean by lazy { forced() ?: (isPowerVr || !flagship()) }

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

    /**
     * Dev builds: force the PowerVR path from adb on any phone, from the app's
     * next start: `setprop debug.square.powervr 1` or `0`.
     */
    private fun forcedPowerVr(): Boolean? {
        if (!dev.lelonio.square.BuildConfig.GLASS_FLAGS) return null
        return when (prop("debug.square.powervr")?.lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
    }

    /**
     * Reads a system property via `android.os.SystemProperties` to avoid forking
     * a `getprop` subprocess during startup, falling back to `getprop` only if
     * reflection fails.
     */
    private fun prop(name: String): String? = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val getter = cls.getMethod("get", String::class.java, String::class.java)
        (getter.invoke(null, name, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrElse {
        runCatching {
            Runtime.getRuntime().exec(arrayOf("getprop", name)).inputStream.bufferedReader().use { it.readText().trim() }
                .takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun detectPowerVr(): Boolean {
        val gpuProps = listOf("ro.hardware.vulkan", "ro.hardware.egl", "ro.gfx.driver.0")
        if (gpuProps.any { key ->
                val value = prop(key)?.lowercase().orEmpty()
                POWERVR_TOKENS.any { token -> value.contains(token) }
            }
        ) {
            return true
        }
        val platformProps = listOf("ro.boot.hardware.platform", "ro.board.platform")
        if (platformProps.any { key -> prop(key)?.lowercase() == "laguna" }) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val soc = Build.SOC_MODEL.orEmpty().uppercase()
            if (soc.contains("TENSOR G5") || soc.startsWith("GS5") || soc.startsWith("LGA")) {
                return true
            }
        }
        val boardFields = listOf(Build.DEVICE, Build.BOARD, Build.HARDWARE)
        return boardFields.any { it.orEmpty().lowercase() in PIXEL_10_CODENAMES }
    }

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

    private val POWERVR_TOKENS = listOf("powervr", "pvr", "rogue", "img")

    private val PIXEL_10_CODENAMES = setOf("mustang", "blazer", "frankel", "rango", "laguna")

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
