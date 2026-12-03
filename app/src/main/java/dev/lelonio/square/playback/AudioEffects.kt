package dev.lelonio.square.playback

import android.content.Context
import androidx.media3.common.PlaybackParameters
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Effect settings shared between the player UI and the playback service.
 *
 * A process-wide object rather than something passed through the media session:
 * the service and the UI run in the same process here, and reverb is not part of
 * the Media3 player interface, so there is no session command that carries it.
 * The service applies the saved speed and effective pitch to the active player.
 *
 * [load] has to be called once before the values mean anything, and it is called
 * from the application object rather than from the service. Nothing may write
 * before it: a value set while the file has not been read is a value written
 * over what was saved, and the whole point of persisting was not to lose the
 * mood the listener set.
 */
object AudioEffects {

    private var prefs: android.content.SharedPreferences? = null

    private val _reverb = MutableStateFlow(0f)

    /** How much reverb, 0 (dry) to 1 (largest space). */
    val reverb: StateFlow<Float> = _reverb.asStateFlow()

    private val _parameters = MutableStateFlow(PlaybackParameters.DEFAULT)
    val parameters: StateFlow<PlaybackParameters> = _parameters.asStateFlow()

    private val _matchPitchWithSpeed = MutableStateFlow(false)
    val matchPitchWithSpeed: StateFlow<Boolean> = _matchPitchWithSpeed.asStateFlow()
    var independentPitch = 1f
        private set

    fun setMatchPitchWithSpeed(enabled: Boolean) {
        val store = prefs ?: return
        if (enabled == _matchPitchWithSpeed.value) return
        val speed = _parameters.value.speed
        _matchPitchWithSpeed.value = enabled
        store.edit().putBoolean(KEY_MATCH_PITCH, enabled).commit()
        _parameters.value = PlaybackParameters(speed, if (enabled) speed else independentPitch)
    }

    private val _karaoke = MutableStateFlow(0f)

    /**
     * How much of the singing to take out, 0 (as recorded) to 1 (as far as this
     * can go).
     *
     * Not what Apple does. Their karaoke is separate recordings — the label's
     * own stems, one per instrument — and there is no such thing to ask Spotify
     * for. What this does is the oldest trick in the book and the only one
     * available to a player holding a finished stereo mix: a voice is almost
     * always mixed dead centre, so taking away what the two channels have in
     * common takes the voice with it. See AudioOutput.
     */
    val karaoke: StateFlow<Float> = _karaoke.asStateFlow()

    fun setKaraoke(amount: Float) {
        val wanted = amount.coerceIn(0f, 1f)
        if (wanted == _karaoke.value) return
        _karaoke.value = wanted
        prefs?.edit()?.putFloat(KEY_KARAOKE, wanted)?.commit()
    }

    fun load(context: Context) {
        if (prefs != null) return
        val store = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        prefs = store
        _reverb.value = store.getFloat(KEY_REVERB, 0f)
        val speed = store.getFloat(KEY_SPEED, 1f)
        independentPitch = store.getFloat(KEY_PITCH, 1f)
        _matchPitchWithSpeed.value = store.getBoolean(KEY_MATCH_PITCH, false)
        _parameters.value = PlaybackParameters(speed, if (_matchPitchWithSpeed.value) speed else independentPitch)
        _karaoke.value = store.getFloat(KEY_KARAOKE, 0f)
        android.util.Log.i(
            "SpotAudio",
            "effects restored: reverb=${_reverb.value} speed=$speed pitch=${_parameters.value.pitch}",
        )
    }

    fun setReverb(amount: Float) {
        val wanted = amount.coerceIn(0f, 1f)
        if (wanted == _reverb.value) return
        _reverb.value = wanted
        val store = prefs ?: return
        // `commit`, not `apply`, and deliberately.
        //
        // These are set by hand a moment before the app is put away, and an
        // asynchronous write does not always survive the process being killed
        // straight afterwards, which is exactly how a setting is "sometimes"
        // lost. One synchronous write per deliberate change is nothing.
        store.edit().putFloat(KEY_REVERB, wanted).commit()
    }

    /** Save the requested effects and publish the parameters the player should use. */
    fun rememberSpeedAndPitch(speed: Float, pitch: Float) {
        val store = prefs ?: return
        val matched = _matchPitchWithSpeed.value
        val parameters = PlaybackParameters(speed, if (matched) speed else pitch)
        if (parameters == _parameters.value) return
        if (!matched) independentPitch = pitch
        store.edit()
            .putFloat(KEY_SPEED, speed)
            .putFloat(KEY_PITCH, independentPitch)
            .commit()
        _parameters.value = parameters
    }

    private const val FILE_NAME = "spot_audio_effects"
    private const val KEY_REVERB = "reverb"
    private const val KEY_SPEED = "speed"
    private const val KEY_PITCH = "pitch"
    private const val KEY_MATCH_PITCH = "match_pitch_with_speed"
    private const val KEY_KARAOKE = "karaoke"
}
