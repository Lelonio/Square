package dev.lelonio.square.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/** The app's language. Windows uses the computer's own; the text is English for now. */
class LanguageStore(context: android.content.Context) {
    val tag: StateFlow<String> = MutableStateFlow("")

    fun language(): String = Locale.getDefault().language
    fun set(tag: String) = Unit
    fun applyToYouTube() = Unit
    fun wrap(base: android.content.Context) = base
}

val AppLanguages: List<Pair<String, String>> = listOf("" to "", "en" to "English")
