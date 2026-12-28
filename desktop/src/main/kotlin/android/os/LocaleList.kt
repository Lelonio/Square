package android.os

import java.util.Locale

class LocaleList(private vararg val locales: Locale) {
    val isEmpty: Boolean get() = locales.isEmpty()
    fun get(index: Int): Locale = locales[index]
    fun size() = locales.size

    companion object {
        fun forLanguageTags(tags: String) =
            LocaleList(*tags.split(',').filter { it.isNotBlank() }.map(Locale::forLanguageTag).toTypedArray())

        fun getEmptyLocaleList() = LocaleList()
    }
}
