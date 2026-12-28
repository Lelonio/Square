package dev.lelonio.square.ui.glass

/** Suspends for about a frame. */
suspend fun awaitFrame() = kotlinx.coroutines.delay(16)
