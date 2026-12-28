package dev.lelonio.square.nativecore

/** Called by the engine, from its own threads. */
fun interface NativeEvents {
    fun onEvent(kind: String, uri: String, positionMs: Long)
}

/**
 * The part of the engine's bridge the desktop app uses.
 *
 * The package and names are the Android app's on purpose: the Rust side exports
 * `Java_dev_lelonio_square_nativecore_NativeBridge_*`, so keeping them means
 * the engine is used exactly as it is.
 */
object NativeBridge {

    fun load() {
        val bundled = System.getProperty("compose.application.resources.dir")
            ?: error("run through Gradle or the packaged app")
        System.load(java.io.File(bundled, "squarecore.dll").absolutePath)
    }

    external fun nativeSetAudioOutput(output: Any)

    external fun nativeStart(
        clientId: String,
        deviceName: String,
        deviceId: String,
        accessToken: String,
        credentialsDir: String,
        cacheDir: String,
        language: String,
        bitrateKbps: Int,
        crossfadeMs: Int,
        listener: NativeEvents,
    )

    external fun nativeLoadQueue(
        urisJson: String,
        index: Int,
        startPlaying: Boolean,
        positionMs: Int,
        contextUri: String,
        playAsContext: Boolean,
    )

    external fun nativePlay()
    external fun nativePause()
    external fun nativeNext()
    external fun nativePrevious()
    external fun nativeSeek(positionMs: Long)
    external fun nativeSetShuffle(shuffle: Boolean)
    external fun nativeSetRepeat(repeatContext: Boolean, repeatTrack: Boolean)
    external fun nativeLyrics(trackUri: String): String
    external fun nativeSetVolume(volume: Int)
    external fun nativeShutdown()

    external fun nativeUsername(): String
    external fun nativeCollectionUri(): String
    external fun nativeRootlist(): String
    external fun nativeContextTracks(contextUri: String): String
    external fun nativeTracksMetadata(urisJson: String): String
    external fun nativeHomeFeed(timeZone: String, language: String, hash: String, appVersion: String): String
    external fun nativeGatewayQuery(
        operation: String,
        hash: String,
        variables: String,
        language: String,
        appVersion: String,
    ): String
}
