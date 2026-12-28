package android.content

open class Context {
    open val applicationContext: Context get() = this
    @Suppress("UNUSED_PARAMETER")
    fun <T> getSystemService(type: Class<T>): T? = null
}
