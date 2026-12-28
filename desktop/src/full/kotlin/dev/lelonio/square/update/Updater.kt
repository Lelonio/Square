package dev.lelonio.square.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Updates install an APK; the Windows build has none to offer. */
class Updater(context: android.content.Context) {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val version: String, val url: String, val bytes: Long, val notes: String = "") : State
        data class Downloading(val progress: Float?) : State
        data object Installing : State
        data class Failed(val reason: String) : State
    }

    val state: StateFlow<State> = MutableStateFlow(State.Idle)
    val confirm: StateFlow<android.content.Intent?> = MutableStateFlow(null)

    suspend fun check() = Unit
    suspend fun checkAndInstall(): State.Available? = null
    fun install(update: State.Available) = Unit
    fun canInstall() = false
    fun permissionIntent() = android.content.Intent()
    fun dismiss() = Unit
    fun confirmShown() = Unit
    fun installAbandoned() = Unit
    fun installFailed(reason: String) = Unit
    fun allowInstalls() = Unit

    companion object {
        const val REPO = "Lelonio/Square"
        const val REASON_PERMISSION = "permission"
        const val REASON_SIGNED_DIFFERENTLY = "signed-differently"
        const val REASON_STORAGE = "storage"
        const val REASON_INSTALL = "install"
        const val RELEASES_URL = "https://github.com/Lelonio/Square/releases/latest"
    }
}
