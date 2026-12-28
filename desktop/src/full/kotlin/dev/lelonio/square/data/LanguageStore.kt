package dev.lelonio.square.data

import dev.lelonio.square.windows.AppResources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** The language the app is read in: the computer's own unless one is chosen. */
class LanguageStore(context: android.content.Context) {
    private val prefs = context.getSharedPreferences("square_language", android.content.Context.MODE_PRIVATE)
    private val _tag = MutableStateFlow(prefs.getString("language", null).orEmpty())

    val tag: StateFlow<String> = _tag.asStateFlow()

    init {
        AppResources.setLanguage(_tag.value)
    }

    fun language(): String = _tag.value.ifEmpty { Locale.getDefault().language }.substringBefore('-')

    fun set(tag: String) {
        // The text first: the window is drawn again as soon as the tag changes.
        AppResources.setLanguage(tag)
        _tag.value = tag
        prefs.edit().putString("language", tag).apply()
        val language = language()
        Thread { runCatching { dev.lelonio.square.nativecore.NativeBridge.setLanguage(language, false) } }.start()
    }

    fun applyToYouTube() = Unit
    fun wrap(base: android.content.Context) = base
}

/**
 * The languages Square is translated into.
 *
 * Kept next to the store rather than in the screen that draws them: the same
 * list has to match res/xml/locales_config.xml, and one list is easier to keep
 * honest than two. Each name is written in its own language, which is how a
 * language picker is read by the person who needs it.
 */
val AppLanguages: List<Pair<String, String>> = listOf(
    "" to "",
    "en" to "English",
    "it" to "Italiano",
    "es" to "Español",
    "fr" to "Français",
    "de" to "Deutsch",
    "pt" to "Português",
    "ru" to "Русский",
    "tr" to "Türkçe",
    "hi" to "हिन्दी",
    "ko" to "한국어",
    "ja" to "日本語",
    "zh-CN" to "简体中文",
    "vi" to "Tiếng Việt",
)
