package dev.lelonio.square.windows

import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/** The app's strings, read from its own strings.xml by the ids in the generated R. */
object AppResources {
    private fun open(name: String) = javaClass.getResourceAsStream("/$name")

    /** Id to "type name", written beside R by the build. */
    private val names: Map<Int, String> by lazy {
        open("resource-ids.txt")?.bufferedReader()?.readLines().orEmpty()
            .associate { it.substringBefore(' ').toInt() to it.substringAfter(' ') }
    }

    private val document by lazy {
        open("strings.xml")?.use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
    }

    private fun elements(tag: String): List<Element> {
        val found = document?.getElementsByTagName(tag) ?: return emptyList()
        return (0 until found.length).map { found.item(it) as Element }
    }

    private val strings by lazy { elements("string").associate { it.getAttribute("name") to unescape(it.textContent) } }

    private val plurals by lazy {
        elements("plurals").associate { plural ->
            val items = plural.getElementsByTagName("item")
            plural.getAttribute("name") to (0 until items.length).associate {
                val item = items.item(it) as Element
                item.getAttribute("quantity") to unescape(item.textContent)
            }
        }
    }

    /** Android's own escapes and the quotes it uses to keep spaces. */
    private fun unescape(raw: String): String {
        val text = raw.trim().let { if (it.length > 1 && it.startsWith('"') && it.endsWith('"')) it.drop(1).dropLast(1) else it }
        return Regex("""\\(u[0-9a-fA-F]{4}|.)""").replace(text) {
            val escape = it.groupValues[1]
            when {
                escape.length > 1 -> escape.drop(1).toInt(16).toChar().toString()
                escape == "n" -> "\n"
                escape == "t" -> "\t"
                else -> escape
            }
        }
    }

    private fun name(id: Int) = names[id]?.substringAfter(' ').orEmpty()

    /** The bundled file of a picture resource: "drawable/name.xml", "mipmap/name.webp". */
    fun picture(id: Int): String {
        val (type, name) = names[id].orEmpty().split(' ', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return listOf("xml", "png", "webp", "jpg").map { "$type/$name.$it" }
            .firstOrNull { javaClass.getResource("/$it") != null }
            ?: error("No picture for $type/$name")
    }

    fun string(id: Int, vararg args: Any?): String {
        val text = strings[name(id)] ?: name(id)
        return if (args.isEmpty()) text else text.format(*args)
    }

    fun plural(id: Int, count: Int, vararg args: Any?): String {
        val forms = plurals[name(id)].orEmpty()
        val text = (if (count == 1) forms["one"] else null) ?: forms["other"] ?: name(id)
        return if (args.isEmpty()) text else text.format(*args)
    }
}
