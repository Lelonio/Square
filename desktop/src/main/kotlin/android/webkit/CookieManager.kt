package android.webkit

/** There is no web view here, so there are no cookies of one to clear. */
class CookieManager private constructor() {
    fun removeAllCookies(callback: Any?) = Unit
    fun flush() = Unit

    companion object {
        private val instance = CookieManager()
        @JvmStatic
        fun getInstance() = instance
    }
}
