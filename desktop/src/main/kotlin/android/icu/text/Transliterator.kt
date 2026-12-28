package android.icu.text

/** Windows has no ICU here: lyrics are left in their own script. */
class Transliterator private constructor() {
    fun transliterate(text: String): String = text

    companion object {
        @JvmStatic
        fun getInstance(id: String) = Transliterator()
    }
}
