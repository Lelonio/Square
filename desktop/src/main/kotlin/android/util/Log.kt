package android.util

object Log {
    fun i(tag: String, message: String): Int = print(tag, message, null)
    fun w(tag: String, message: String): Int = print(tag, message, null)
    fun w(tag: String, message: String, error: Throwable): Int = print(tag, message, error)

    private fun print(tag: String, message: String, error: Throwable?): Int {
        System.err.println("$tag: $message ${error ?: ""}")
        return 0
    }
}
