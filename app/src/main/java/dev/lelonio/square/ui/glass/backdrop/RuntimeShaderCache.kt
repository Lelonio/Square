/*
 * Vendored from Kyant0/backdrop v2.0.0 (io.github.kyant0:backdrop)
 * https://github.com/Kyant0/backdrop — Copyright 2025 Kyant0, Apache License 2.0
 *
 * Vendored so the library ships as source with this app (binary AARs compiled
 * against older Compose broke at runtime) and to add a backdrop resolution
 * scale for cheaper effect rendering. KMP expect/actual declarations were
 * merged into this single Android source set. Package renamed accordingly.
 */
package dev.lelonio.square.ui.glass.backdrop

import org.intellij.lang.annotations.Language

sealed interface RuntimeShaderCache {

    fun obtainRuntimeShader(key: String, @Language("AGSL") string: String): RuntimeShader
}

internal class RuntimeShaderCacheImpl : RuntimeShaderCache {

    private class Taken(val source: String, val shader: RuntimeShader)

    private val runtimeShaders = mutableMapOf<String, Taken>()

    override fun obtainRuntimeShader(key: String, string: String): RuntimeShader {
        return runtimeShaders.getOrPut(key) {
            val idle = spare[string]
            val shader =
                if (idle.isNullOrEmpty()) RuntimeShader(string) else idle.removeAt(idle.lastIndex)
            Taken(string, shader)
        }.shader
    }

    fun clear() {
        for (taken in runtimeShaders.values) {
            val idle = spare.getOrPut(taken.source) { ArrayList() }
            if (idle.size < MAX_SPARE) idle.add(taken.shader)
        }
        runtimeShaders.clear()
    }

    private companion object {
        /**
         * Compiled shaders no pane has at the moment, by their source. Compiling
         * one takes milliseconds on the main thread, and a page arriving brings
         * a score of panes with the same few. A pane has its own to itself for
         * as long as it is there. Only touched on the main thread.
         */
        val spare = HashMap<String, ArrayList<RuntimeShader>>()

        /** Of one source: about two pages' worth of panes. */
        const val MAX_SPARE = 32
    }
}
