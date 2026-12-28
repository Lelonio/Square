package dev.lelonio.square.playback

import android.os.Looper
import dev.lelonio.square.SquareApplication
import dev.lelonio.square.auth.EngineCredentials
import dev.lelonio.square.auth.SpotifyOAuth
import dev.lelonio.square.backend.PlaybackHost
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What holds the player on Windows. The phone runs it as a background service;
 * here it lives as long as the window, and does the same two things: build the
 * player, and start the engine once there is an account to start it for.
 */
object PlaybackService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: LibrespotPlayer? = null
    private var starting = false

    /** Called once, on the window's thread. */
    fun player(app: SquareApplication): LibrespotPlayer = player ?: run {
        val host = object : PlaybackHost {
            override val context: android.content.Context = app
            override val looper: Looper = Looper.getMainLooper()
        }
        (app.spotifyBackend.createPlayer(host) as LibrespotPlayer).also {
            player = it
            NativeBridge.setAudioOutput(app.spotifyBackend.audioOutput)
        }
    }

    fun connect(context: android.content.Context) {
        val app = context.applicationContext as SquareApplication
        scope.launch {
            if (starting || NativeBridge.isConnected || !app.spotifySignedIn) return@launch
            starting = true
            val engine = player(app)
            runCatching {
                withContext(Dispatchers.IO) {
                    app.downloads.load()
                    runCatching { NativeBridge.setDownloadRoot(app.downloads.root.absolutePath) }
                    // Empty is allowed: the engine keeps its own credential once
                    // it has logged in, and prefers it.
                    val token = runCatching { app.tokenStore.validAccessToken() }
                        .getOrElse { if (EngineCredentials.exist(app)) "" else throw it }
                    NativeBridge.start(
                        clientId = SpotifyOAuth.CLIENT_ID,
                        deviceName = ConnectName.of(app),
                        deviceId = app.preferences.deviceId(),
                        accessToken = token,
                        credentialsDir = app.filesDir.resolve("librespot").absolutePath,
                        cacheDir = app.cacheDir.absolutePath,
                        language = java.util.Locale.getDefault().language,
                        bitrateKbps = app.quality.bitrateKbps(),
                        crossfadeMs = app.crossfade.durationMs(),
                        listener = engine,
                    )
                    runCatching { NativeBridge.setSkipFade(app.preferences.skipFadeMs()) }
                }
            }.onSuccess {
                OfflineMode.setNoSession(runCatching { NativeBridge.isOffline }.getOrDefault(false))
            }.onFailure {
                android.util.Log.e("PlaybackService", "engine start failed", it)
                OfflineMode.setNoSession(true)
                SessionKeeper.sessionMissing()
            }
            starting = false
        }
    }
}
