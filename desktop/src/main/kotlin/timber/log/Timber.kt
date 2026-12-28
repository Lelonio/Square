package timber.log

/** The logging calls the app makes, printed to the console. */
object Timber {
    open class Tree
    class DebugTree : Tree()

    fun plant(@Suppress("UNUSED_PARAMETER") tree: Tree) = Unit
    fun tag(tag: String) = Tagged(tag)

    private val plain = Tagged("Square")
    fun v(message: String, vararg args: Any?) = plain.v(message, *args)
    fun d(message: String, vararg args: Any?) = plain.d(message, *args)
    fun i(message: String, vararg args: Any?) = plain.i(message, *args)
    fun w(message: String, vararg args: Any?) = plain.w(message, *args)
    fun e(message: String, vararg args: Any?) = plain.e(message, *args)
    fun d(error: Throwable?, message: String = "", vararg args: Any?) = plain.d(error, message, *args)
    fun i(error: Throwable?, message: String = "", vararg args: Any?) = plain.i(error, message, *args)
    fun w(error: Throwable?, message: String = "", vararg args: Any?) = plain.w(error, message, *args)
    fun e(error: Throwable?, message: String = "", vararg args: Any?) = plain.e(error, message, *args)

    class Tagged(private val tag: String) {
        fun v(message: String, vararg args: Any?) = write(null, message, args)
        fun d(message: String, vararg args: Any?) = write(null, message, args)
        fun i(message: String, vararg args: Any?) = write(null, message, args)
        fun w(message: String, vararg args: Any?) = write(null, message, args)
        fun e(message: String, vararg args: Any?) = write(null, message, args)
        fun d(error: Throwable?, message: String = "", vararg args: Any?) = write(error, message, args)
        fun i(error: Throwable?, message: String = "", vararg args: Any?) = write(error, message, args)
        fun w(error: Throwable?, message: String = "", vararg args: Any?) = write(error, message, args)
        fun e(error: Throwable?, message: String = "", vararg args: Any?) = write(error, message, args)

        private fun write(error: Throwable?, message: String, args: Array<out Any?>) {
            System.err.println("$tag: ${if (args.isEmpty()) message else message.format(*args)} ${error ?: ""}")
        }
    }
}
