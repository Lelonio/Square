package dev.lelonio.square.playback.websdk

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Playback through Spotify's web player needs Android's WebView. */
object WebSdkRecovery {
    val inUse: StateFlow<Boolean> = MutableStateFlow(false)
    val setupRequests: StateFlow<Int> = MutableStateFlow(0)
    val configured: SharedFlow<Unit> = MutableSharedFlow()

    fun applies(context: android.content.Context) = false
    fun isConfigured(context: android.content.Context) = false
    fun refresh(context: android.content.Context) = Unit
    fun requestSetup() = Unit
    fun consume(request: Int) = Unit
}

class WebSdkActivity

class WebSdkAccount(context: android.content.Context) {
    val configured = false
    fun enable() = Unit
    fun disconnect() = Unit
}
