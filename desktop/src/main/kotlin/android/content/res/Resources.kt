package android.content.res

import dev.lelonio.square.windows.AppResources

class Resources private constructor() {
    val configuration = Configuration()
    val displayMetrics = android.util.DisplayMetrics()

    fun getString(id: Int): String = AppResources.string(id)
    fun getString(id: Int, vararg args: Any?): String = AppResources.string(id, *args)
    fun getQuantityString(id: Int, count: Int, vararg args: Any?): String = AppResources.plural(id, count, *args)

    companion object {
        private val system = Resources()
        @JvmStatic
        fun getSystem() = system
    }
}
