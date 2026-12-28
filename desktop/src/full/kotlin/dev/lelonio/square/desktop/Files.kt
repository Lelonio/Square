package dev.lelonio.square.desktop

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Android's rename replaces what is already there; Windows' refuses to. The app
 * saves by writing beside a file and renaming over it, so it asks for this one.
 */
fun moveOver(from: File, to: File): Boolean = try {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
    true
} catch (e: IOException) {
    System.err.println("could not replace ${to.name}: $e")
    false
}
