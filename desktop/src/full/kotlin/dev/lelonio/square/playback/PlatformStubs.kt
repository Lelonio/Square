package dev.lelonio.square.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Windows chooses the output itself, so there is one. */
object AudioRoute {
    enum class Kind { SPEAKER, WIRED, BLUETOOTH, USB, OTHER }

    data class Output(val key: String, val kind: Kind, val name: String)

    val current: StateFlow<Output> = MutableStateFlow(Output("speaker", Kind.SPEAKER, ""))

    fun onChange(listener: (Output) -> Unit) = Unit
    fun start(context: android.content.Context) = Unit
    fun kindOf(key: String): Kind = when {
        key == "speaker" -> Kind.SPEAKER
        key == "wired" -> Kind.WIRED
        key.startsWith("bluetooth") -> Kind.BLUETOOTH
        key.startsWith("usb") -> Kind.USB
        else -> Kind.OTHER
    }
}

class NetworkWatch(context: android.content.Context, scope: kotlinx.coroutines.CoroutineScope) {
    fun start() = Unit

    companion object {
        var gone = false
        var turns = 0
    }
}
