package android.content

import android.net.Uri
import android.os.Bundle

/** A request to open or share something; see Context.startActivity. */
class Intent(var action: String? = null, var data: Uri? = null) {
    /** Starting a screen of the app by its class: there are none to start here. */
    constructor(context: Context, screen: Class<*>) : this()

    val extras = Bundle()
    @set:JvmName("assignType")
    var type: String? = null
    var flags = 0

    val dataString: String? get() = data?.toString()

    fun setType(mime: String?) = apply { type = mime }
    fun addFlags(more: Int) = apply { flags = flags or more }
    fun setPackage(@Suppress("UNUSED_PARAMETER") name: String?) = this
    fun putExtra(key: String, value: String?) = apply { extras.putString(key, value) }
    fun putExtra(key: String, value: Boolean) = apply { extras.putBoolean(key, value) }
    fun putExtra(key: String, value: Int) = apply { extras.putInt(key, value) }
    fun putExtra(key: String, value: Long) = apply { extras.putLong(key, value) }
    fun putExtra(key: String, value: Float) = apply { extras.putFloat(key, value) }
    fun hasExtra(key: String) = extras.containsKey(key)
    fun getStringExtra(key: String) = extras.getString(key)
    fun getBooleanExtra(key: String, fallback: Boolean) = extras.getBoolean(key, fallback)
    fun getIntExtra(key: String, fallback: Int) = extras.getInt(key, fallback)
    fun getFloatExtra(key: String, fallback: Float) = extras.getFloat(key, fallback)

    companion object {
        const val ACTION_MAIN = "android.intent.action.MAIN"
        const val ACTION_VIEW = "android.intent.action.VIEW"
        const val ACTION_SEND = "android.intent.action.SEND"
        const val EXTRA_TEXT = "android.intent.extra.TEXT"
        const val EXTRA_SUBJECT = "android.intent.extra.SUBJECT"
        const val EXTRA_STREAM = "android.intent.extra.STREAM"
        const val EXTRA_INTENT = "android.intent.extra.INTENT"
        const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
        const val FLAG_GRANT_READ_URI_PERMISSION = 1

        @JvmStatic
        fun createChooser(target: Intent, title: CharSequence?): Intent = target
    }
}
