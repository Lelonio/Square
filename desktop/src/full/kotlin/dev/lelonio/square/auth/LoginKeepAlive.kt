package dev.lelonio.square.auth

/** Android needs a service to stay alive while the browser signs in; Windows does not. */
object LoginKeepAlive {
    fun start(context: android.content.Context) = Unit
    fun stop(context: android.content.Context) = Unit
}
