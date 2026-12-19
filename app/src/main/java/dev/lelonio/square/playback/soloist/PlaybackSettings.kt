package dev.lelonio.square.playback.soloist

import android.util.Log
import dev.lelonio.square.nativecore.NativeBridge
import org.json.JSONArray
import org.json.JSONObject

/**
 * Spotify's playback settings, kept by its servers for each device: where
 * Soloist takes its stream quality from.
 *
 * Soloist read the quality from its prefs file until it moved it here, the
 * first time it ran ("audio.non_metered_quality_migrated_to_playback_settings").
 * From then on the quality Square wrote there was never heard, and every
 * song came lossless whatever was chosen. Written here, Soloist is told at
 * once and takes it from its next song, as when the Spotify app sets the
 * quality of a Connect device.
 *
 * The service answers JSON over spclient, field names as in its proto.
 */
internal object PlaybackSettings {
    private const val TAG = "PlaybackSettings"
    private const val SERVICE = "/playback-settings/spotify.playbacksettings.PlaybackSettingsService"
    private const val JSON = "Content-Type: application/json\nAccept: application/json"

    /** `spotify.common.media.AudioQuality`, which numbers levels as Soloist's prefs do; 6 is 24-bit lossless. */
    private val levels = mapOf(
        "LOW" to 1, "NORMAL" to 2, "HIGH" to 3, "VERY_HIGH" to 4, "HIFI" to 5, "HIFI_24" to 6,
    )

    /** The quality [deviceId] plays at, as Square numbers it (5 lossless), or null when unknown. */
    fun quality(deviceId: String): Int? = runCatching {
        val request = JSONObject().put(
            "devices",
            JSONArray().put(JSONObject().put("device_descriptor", JSONObject().put("device_id", deviceId))),
        )
        val reply = JSONObject(call("GetDeviceSettings", request))
        val name = reply.optJSONArray("device_settings")?.optJSONObject(0)?.optString("audio_quality")
        // Lossless, at whatever depth: the one lossless choice Square offers.
        levels[name]?.coerceAtMost(5)
    }.onFailure { Log.w(TAG, "quality of $deviceId: ${it.message}") }.getOrNull()

    /** Sets the quality [deviceId] plays at: [level] as Square numbers it, 2 to 5. */
    fun setQuality(deviceId: String, level: Int): Boolean = runCatching {
        val field = JSONObject()
            .put("id", "AUDIO_QUALITY")
            .put("value", JSONObject().put("int_value", level))
            .put("changed_at_ms", System.currentTimeMillis().toString())
        val request = JSONObject()
            .put("device_descriptor", JSONObject().put("device_id", deviceId))
            .put("field", JSONArray().put(field))
        call("WriteDeviceValue", request)
        Log.i(TAG, "quality of $deviceId set to $level")
        true
    }.onFailure { Log.w(TAG, "setting the quality of $deviceId: ${it.message}") }.getOrDefault(false)

    private fun call(method: String, request: JSONObject): String =
        String(NativeBridge.spclientBytes("POST", "$SERVICE/$method", request.toString().toByteArray(), JSON))
}
