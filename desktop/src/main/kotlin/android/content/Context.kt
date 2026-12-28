package android.content

import dev.lelonio.square.windows.AppResources
import java.io.File

open class Context {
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

    @Suppress("UNUSED_PARAMETER")
    fun <T> getSystemService(type: Class<T>): T? = null

    private fun folder(name: String) =
        File(System.getProperty("user.home"), ".square-desktop/$name").apply { mkdirs() }

    companion object {
        const val MODE_PRIVATE = 0
    }
}
