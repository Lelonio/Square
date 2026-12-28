package android.content

import dev.lelonio.square.windows.AppResources
import java.io.File

open class Context {
    open val resources: android.content.res.Resources get() = android.content.res.Resources.getSystem()
    val contentResolver = ContentResolver()
    val packageManager = android.content.pm.PackageManager()
    val applicationInfo = android.content.pm.ApplicationInfo()

    fun checkSelfPermission(permission: String): Int = android.content.pm.PackageManager.PERMISSION_GRANTED
    fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter): Intent? = null
    fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter, flags: Int): Intent? = null
    fun unregisterReceiver(receiver: BroadcastReceiver) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun getColor(id: Int): Int = 0xFF1ED760.toInt()

    fun getSystemService(name: String): Any? = null
    open val applicationContext: Context get() = this
    val packageName = "dev.lelonio.square"
    val filesDir: File get() = folder("files")
    val cacheDir: File get() = folder("cache")

    @Suppress("UNUSED_PARAMETER")
    fun getExternalFilesDir(type: String?): File = folder("external")

    fun getString(id: Int): String = AppResources.string(id)
    fun getString(id: Int, vararg args: Any?): String = AppResources.string(id, *args)

    @Suppress("UNUSED_PARAMETER")
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        FilePreferences.of(File(folder("preferences"), "$name.json"))

    /** A link opens in the browser; shared text goes to the clipboard. */
    fun startActivity(intent: Intent) {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)
        val link = intent.dataString
        if (link != null) {
            java.awt.Desktop.getDesktop().browse(java.net.URI(link))
        } else if (text != null) {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard
                .setContents(java.awt.datatransfer.StringSelection(text), null)
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun <T> getSystemService(type: Class<T>): T? =
        if (type == android.net.ConnectivityManager::class.java) type.cast(android.net.ConnectivityManager()) else null

    private fun folder(name: String) =
        File(System.getProperty("user.home"), ".square-desktop/$name").apply { mkdirs() }

    companion object {
        const val MODE_PRIVATE = 0
        const val ACTIVITY_SERVICE = "activity"
        const val POWER_SERVICE = "power"
        const val AUDIO_SERVICE = "audio"
    }
}
