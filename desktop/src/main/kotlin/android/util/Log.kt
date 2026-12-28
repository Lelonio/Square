package android.util

object Log {
    @JvmStatic
    fun v(tag: String, message: String): Int = print(tag, message, null)
    @JvmStatic
    fun d(tag: String, message: String): Int = print(tag, message, null)
    @JvmStatic
    fun d(tag: String, message: String, error: Throwable?): Int = print(tag, message, error)
    @JvmStatic
    fun i(tag: String, message: String, error: Throwable?): Int = print(tag, message, error)
    @JvmStatic
    fun e(tag: String, message: String): Int = print(tag, message, null)
    @JvmStatic
    fun e(tag: String, message: String, error: Throwable?): Int = print(tag, message, error)
    @JvmStatic
    fun i(tag: String, message: String): Int = print(tag, message, null)
    @JvmStatic
    fun w(tag: String, message: String): Int = print(tag, message, null)
    @JvmStatic
    fun w(tag: String, message: String, error: Throwable): Int = print(tag, message, error)

    @JvmStatic
    fun getStackTraceString(error: Throwable?): String = error?.stackTraceToString().orEmpty()

    private fun print(tag: String, message: String, error: Throwable?): Int {
        System.err.println("$tag: $message ${error ?: ""}")
        return 0
    }
}
