package android.content

/** Nothing is broadcast on a PC; the app only listens for a developer's switches. */
abstract class BroadcastReceiver {
    abstract fun onReceive(context: Context, intent: Intent)
}

class IntentFilter(val action: String? = null) {
    fun addAction(action: String) = Unit
}
