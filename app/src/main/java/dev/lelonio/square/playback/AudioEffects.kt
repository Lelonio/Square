package dev.lelonio.square.playback

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Effect settings shared between the player UI and the playback service.
 *
 * A process-wide object rather than something passed through the media session:
 * the service and the UI run in the same process here, and reverb is not part of
 * the Media3 player interface, so there is no session command that carries it.
 * Speed and pitch deliberately do *not* live here — those are real
 * [androidx.media3.common.Player] state and go through `setPlaybackParameters`,
 * so the notification and any connected controller see them too.
 *
 * Persisted, on second thoughts. The first version deliberately reset on every
 * launch, on the reasoning that an app which reopened sounding altered would
 * seem broken. In use that was the wrong call: setting a slowed-and-reverbed
 * mood and losing it on the next launch — or on the next playlist — is the more
 * annoying of the two, and the effects panel makes the current state plain.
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

    private val _speed = MutableStateFlow(1f)

    /**
     * Tempo, mirrored here only so it can be saved.
     *
     * The player remains the source of truth for playback: speed and pitch are
     * real [androidx.media3.common.Player] state and reach the engine through
     * `setPlaybackParameters`, so the notification and any connected controller
     * see them. This copy exists to survive a restart, not to drive anything.
     */
    val speed: StateFlow<Float> = _speed.asStateFlow()

    private val _pitch = MutableStateFlow(1f)
    val pitch: StateFlow<Float> = _pitch.asStateFlow()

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
        if (wanted > 0f && _acapella.value > 0f) setAcapella(0f)
        prefs?.edit()?.putFloat(KEY_KARAOKE, wanted)?.commit()
        if (wanted > 0f) dev.lelonio.square.playback.stems.Stems.want()
    }

    private val _acapella = MutableStateFlow(0f)

    /**
     * The opposite of [karaoke]: how much of everything but the singing to
     * take out, keeping what sits in the middle of the mix. The same
     * measurement turned round, with the same limits; the two exclude each
     * other.
     */
    val acapella: StateFlow<Float> = _acapella.asStateFlow()

    fun setAcapella(amount: Float) {
        val wanted = amount.coerceIn(0f, 1f)
        if (wanted == _acapella.value) return
        _acapella.value = wanted
        if (wanted > 0f && _karaoke.value > 0f) setKaraoke(0f)
        prefs?.edit()?.putFloat(KEY_ACAPELLA, wanted)?.commit()
        if (wanted > 0f) dev.lelonio.square.playback.stems.Stems.want()
    }

    /**
     * What the separation is asked for: the karaoke's amount, or the a
     * cappella's as a negative one.
     */
    fun vocalAmount(): Float = _acapella.value.takeIf { it > 0f }?.let { -it } ?: _karaoke.value

    private val _eightD = MutableStateFlow(0f)

    /** How far the song turns round the head ("8D"); see EightD. */
    val eightD: StateFlow<Float> = _eightD.asStateFlow()

    fun setEightD(amount: Float) {
        val wanted = amount.coerceIn(0f, 1f)
        if (wanted == _eightD.value) return
        _eightD.value = wanted
        prefs?.edit()?.putFloat(KEY_EIGHT_D, wanted)?.commit()
    }

    fun load(context: Context) {
        if (prefs != null) return
        val store = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
        prefs = store
        _reverb.value = store.getFloat(KEY_REVERB, 0f)
        _speed.value = store.getFloat(KEY_SPEED, 1f)
        _pitch.value = store.getFloat(KEY_PITCH, 1f)
        _karaoke.value = store.getFloat(KEY_KARAOKE, 0f)
        _acapella.value = store.getFloat(KEY_ACAPELLA, 0f)
        _eightD.value = store.getFloat(KEY_EIGHT_D, 0f)
        dev.lelonio.square.playback.stems.Stems.init(context)
        android.util.Log.i(
            "SpotAudio",
            "effects restored: reverb=${_reverb.value} speed=${_speed.value} pitch=${_pitch.value}",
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

    /** Whether an episode of a podcast is what plays; see [turnTo]. */
    private var episode = false

    private fun speedKey() = if (episode) KEY_EPISODE_SPEED else KEY_SPEED

    /**
     * Told what plays now. Episodes have a tempo of their own: the button on
     * one sped up every song after it too, where there is no button to set it
     * back. Returns the tempo to go on at, null where it stays as it is.
     */
    fun turnTo(episode: Boolean): Float? {
        val store = prefs ?: return null
        if (episode == this.episode) return null
        this.episode = episode
        return store.getFloat(speedKey(), 1f).takeIf { it != _speed.value }
    }

    /**
     * Records what was last sent to the player, so a restart can restore it.
     *
     * Ignored until the file has been read. Media3 announces the playback
     * parameters of a player that has just been built, which are 1.0 and 1.0,
     * and taking that for an instruction wrote the default over a saved speed
     * before anyone had touched anything.
     */
    fun rememberSpeedAndPitch(speed: Float, pitch: Float) {
        val store = prefs ?: return
        if (speed == _speed.value && pitch == _pitch.value) return
        _speed.value = speed
        _pitch.value = pitch
        store.edit()
            .putFloat(speedKey(), speed)
            .putFloat(KEY_PITCH, pitch)
            .commit()
    }

    private const val FILE_NAME = "spot_audio_effects"
    private const val KEY_REVERB = "reverb"
    private const val KEY_SPEED = "speed"
    private const val KEY_EPISODE_SPEED = "episode_speed"
    private const val KEY_PITCH = "pitch"
    private const val KEY_KARAOKE = "karaoke"
    private const val KEY_ACAPELLA = "acapella"
    private const val KEY_EIGHT_D = "eight_d"
}
