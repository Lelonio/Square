package dev.lelonio.square.diagnostics

import java.io.File

/** The phone's crash and problem report; errors here go to the console. */
object WidevineProbe {
    fun register(context: android.content.Context) = Unit
}

/** The phone's crash and problem report; errors here go to the console. */
object Report {
    fun install(context: android.content.Context) = Unit
    suspend fun build(context: android.content.Context, names: List<String>): File =
        File(context.cacheDir, "report.txt").apply { writeText("Square for Windows\n" + names.joinToString("\n")) }

    fun share(context: android.content.Context, file: File) {
        java.awt.Desktop.getDesktop().open(file)
    }
}
