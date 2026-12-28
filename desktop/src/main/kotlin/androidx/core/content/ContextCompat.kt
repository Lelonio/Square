package androidx.core.content

object ContextCompat {
    const val RECEIVER_EXPORTED = 2

    fun registerReceiver(
        context: android.content.Context,
        receiver: android.content.BroadcastReceiver,
        filter: android.content.IntentFilter,
        flags: Int,
    ) = Unit
}
