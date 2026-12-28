package android.widget

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

class Toast private constructor(private val text: CharSequence) {
    fun show() {
        System.err.println("Toast: $text")
        shown.value = Message(text.toString())
    }

    /** One showing; two with the same words are still two. */
    class Message(val text: String)

    companion object {
        const val LENGTH_SHORT = 0
        const val LENGTH_LONG = 1

        /** The last message, for the window to draw. */
        val shown = MutableStateFlow<Message?>(null)

        @JvmStatic
        fun makeText(context: Context, text: CharSequence, duration: Int) = Toast(text)
        @JvmStatic
        fun makeText(context: Context, id: Int, duration: Int) = Toast(context.getString(id))
    }
}
