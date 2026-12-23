package dev.lelonio.square.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * The year's Wrapped, as Spotify's own app reads it.
 *
 * Spotify's app asks the watch feed for the feed called "wrapped" and gets
 * back every story as one protobuf answer: each a scene of styled lines,
 * covers and the song that plays under it, plus the Rive animations that
 * carry it there. Square has no Rive; it keeps the words, the numbers, the
 * covers and the song, and draws them in its own way (see WrappedStories).
 *
 * Nothing here knows the schema by name. A line of text is a message with a
 * string in field 1 and a type style in field 9 (and its colour in field 2);
 * a sentence with blanks is a line whose text holds "$1" followed by the lines
 * that fill it. The few parts that are interactive in Spotify's app — a quiz,
 * a "try again" — are left out by where they sit, which is what the numbers in
 * [SKIPPED] are.
 */
object SpotifyWrapped {

    /** One story, as Square shows it. */
    data class Story(
        val id: String,
        /** Spotify's own one-line description of it, read out by TalkBack. */
        val title: String,
        /** The story's colour: the one its words are written in. */
        val accent: Long?,
        val blocks: List<Block>,
        /** The song Spotify plays under it, when there is one. */
        val song: Song?,
        /** The colour of the page under it. */
        val ground: Long? = null,
        /** Spotify's animated background for it, when it has one. */
        val background: Animation? = null,
        /**
         * What plays under it: the stretch of its song Spotify picked (the
         * song's 30-second preview), or a sound of the Wrapped's own.
         */
        val audio: String? = null,
    )

    /**
     * A Rive file and the pictures it asks for by name, which Spotify keeps
     * apart from it: the grain, the map of the world, the avatars.
     */
    data class Animation(val url: String, val images: Map<String, String>)

    sealed interface Block {
        /**
         * [style] is Spotify's: 1 the largest, 9 the smallest. [weight] and
         * [width] are its variable font's axes (width 100 normal, 150 wide);
         * [box] the pill it sits on, if any.
         */
        data class Line(
            val text: String,
            val style: Int,
            val color: Long?,
            val weight: Int = 400,
            val width: Int = 100,
            val centered: Boolean = true,
            val box: Pill? = null,
        ) : Block

        /** A ranked row: a place, a name and what it is by. */
        data class Row(val rank: String, val name: String, val detail: String?, val box: Pill? = null) : Block

        /** A number counted up, such as the minutes listened. */
        data class Count(val value: Long) : Block

        data class Covers(val urls: List<String>) : Block
    }

    /** The dark, grained pill Spotify sets a line on: colour, corner, padding (dp). */
    data class Pill(val color: Long, val radius: Int, val horizontal: Int, val vertical: Int)

    data class Song(val uri: String, val name: String, val artist: String, val cover: String?)

    private val _stories = MutableStateFlow<List<Story>?>(null)

    /** Null until asked for, empty when this account has no Wrapped. */
    val stories: StateFlow<List<Story>?> = _stories

    private val lock = Mutex()

    private val _playlists = MutableStateFlow<List<String>>(emptyList())

    /** The account's own Wrapped playlists the stories point to ("Your Top Songs 2026"). */
    val playlists: StateFlow<List<String>> = _playlists

    /** Unasked again, for the next account to sign in. */
    fun forget() {
        _stories.value = null
        _playlists.value = emptyList()
    }

    /**
     * Reads the Wrapped once per run of the app. [token] is a token good for
     * spclient; null (another source, signed out) leaves it unasked.
     */
    suspend fun load(token: String?) {
        if (token == null || _stories.value != null) return
        lock.withLock {
            if (_stories.value != null) return
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = fetch(token)
                    _playlists.value = Regex("spotify:playlist:[A-Za-z0-9]{22}")
                        .findAll(String(bytes, Charsets.ISO_8859_1)).map { it.value }.distinct().toList()
                    parse(bytes)
                }
                    .onFailure { android.util.Log.i(TAG, "no Wrapped: ${it.message}") }
                    .getOrNull()
            }
            // A failure leaves it unasked, so the next visit to home tries again.
            if (read != null) _stories.value = read
        }
    }

    private fun fetch(token: String): ByteArray {
        val connection = URL("https://spclient.wg.spotify.com/watch-feed-view/v1/feed")
            .openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.doOutput = true
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Content-Type", "application/protobuf")
        connection.setRequestProperty("Accept", "application/protobuf")
        // The stories are written in the language asked for.
        connection.setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())
        connection.outputStream.use { it.write(request()) }
        val code = connection.responseCode
        if (code != 200) error("HTTP $code")
        return connection.inputStream.use { it.readBytes() }
    }

    /**
     * The request Spotify's app sends for the start of its Wrapped: the feed's
     * id, the story to open at, and an empty page token. Without the page the
     * feed answers 400.
     */
    private fun request(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun varint(value: Int) {
            var v = value
            while (v >= 0x80) {
                out.write((v and 0x7f) or 0x80); v = v ushr 7
            }
            out.write(v)
        }
        fun field(number: Int, bytes: ByteArray) {
            varint(number shl 3 or 2); varint(bytes.size); out.write(bytes)
        }
        fun entry(key: String, value: String): ByteArray {
            val inner = java.io.ByteArrayOutputStream()
            for ((n, text) in listOf(1 to key, 2 to value)) {
                val bytes = text.toByteArray()
                inner.write(n shl 3 or 2); inner.write(bytes.size); inner.write(bytes)
            }
            return inner.toByteArray()
        }
        field(1, "wrapped".toByteArray())
        field(99, entry("itemId", "intro-1"))
        field(101, ByteArray(0))
        return out.toByteArray()
    }

    // ---- reading the answer -------------------------------------------------

    private class Field(val number: Int, val varint: Long, val bytes: ByteArray?)

    /** The message's fields, or null when [bytes] is not one. */
    private fun fields(bytes: ByteArray): List<Field>? {
        val out = ArrayList<Field>()
        var i = 0
        fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                if (i >= bytes.size || shift > 63) throw IllegalStateException()
                val b = bytes[i++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b < 0x80) return result
                shift += 7
            }
        }
        return try {
            while (i < bytes.size) {
                val key = varint()
                val number = (key ushr 3).toInt()
                if (number <= 0) return null
                when ((key and 7).toInt()) {
                    0 -> out += Field(number, varint(), null)
                    1 -> { i += 8; if (i > bytes.size) return null }
                    5 -> { i += 4; if (i > bytes.size) return null }
                    2 -> {
                        val length = varint().toInt()
                        if (length < 0 || i + length > bytes.size) return null
                        out += Field(number, 0, bytes.copyOfRange(i, i + length))
                        i += length
                    }
                    else -> return null
                }
            }
            out
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun text(bytes: ByteArray?): String? {
        if (bytes == null) return null
        val decoded = runCatching {
            java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        }.getOrNull() ?: return null
        return decoded.takeIf { s -> s.all { !Character.isISOControl(it) || it == '\n' } }
    }

    private fun color(hex: String?): Long? {
        if (hex == null || !hex.startsWith('#')) return null
        val digits = hex.drop(1)
        val value = digits.toLongOrNull(16) ?: return null
        return when (digits.length) {
            6 -> 0xFF000000L or value
            8 -> value
            else -> null
        }
    }

    private data class Run(
        val text: String,
        val style: Int,
        val color: Long?,
        val weight: Int,
        val width: Int,
        val centered: Boolean = true,
        val box: Pill? = null,
    )

    /**
     * A line of text: a string in 1, a style in 9, maybe a colour in 2, and
     * in 5 the font's weight (4) and width (5), absent for plain body text.
     */
    private fun run(message: List<Field>): Run? {
        val string = text(message.firstOrNull { it.number == 1 }?.bytes) ?: return null
        val style = message.firstOrNull { it.number == 9 && it.bytes == null } ?: return null
        val hex = text(message.firstOrNull { it.number == 2 }?.bytes)
        val font = message.firstOrNull { it.number == 5 }?.bytes?.let(::fields).orEmpty()
        val weight = font.firstOrNull { it.number == 4 && it.bytes == null }?.varint?.toInt() ?: 400
        val width = font.firstOrNull { it.number == 5 && it.bytes == null }?.varint?.toInt() ?: 100
        return Run(string, style.varint.toInt(), color(hex), weight, width)
    }

    /** A pill: colour in 1, corner in 3, padding across in 4 and down in 5. */
    private fun pill(message: List<Field>): Pill? {
        val fill = color(text(message.firstOrNull { it.number == 1 }?.bytes)) ?: return null
        fun n(number: Int) = message.firstOrNull { it.number == number && it.bytes == null }?.varint?.toInt() ?: 0
        return Pill(fill, n(3), n(4), n(5))
    }

    /**
     * The parts of a scene that are a game in Spotify's app, or what it shows
     * when a story fails to load, by the scene's kind and the field under it.
     */
    private val SKIPPED: Set<String> = setOf(
        // The listening-age quiz: the guess, not the answer.
        "30/1",
        // The song journey's "couldn't load this story".
        "14/3/6",
        // The listening place's "try again".
        "33/10", "33/11", "33/12",
        // The minutes' cheers, one of which the animation picks.
        "21/3",
        // "people have opened their Wrapped", whose number is animated.
        "29/3",
    )

    /** Scenes that are only a game, told again plainly in the next one. */
    private val SKIPPED_SCENES = setOf(
        // The top artists' cards to rip open.
        16,
        // The crate of albums to dig through.
        2,
    )

    private fun parse(bytes: ByteArray): List<Story> {
        val stories = ArrayList<Story>()
        for (item in fields(bytes).orEmpty()) {
            if (item.number != 2) continue
            val wrapper = fields(item.bytes ?: continue) ?: continue
            val type = text(wrapper.firstOrNull { it.number == 1 }?.bytes)
            if (type != "type.googleapis.com/spotify.wrapped.v1.WrappedLayout") continue
            val layout = fields(wrapper.firstOrNull { it.number == 2 }?.bytes ?: continue) ?: continue
            story(layout)?.let { stories += it }
        }
        return stories
    }

    private fun story(layout: List<Field>): Story? {
        val id = text(layout.firstOrNull { it.number == 1 }?.bytes) ?: return null
        val scene = layout.firstOrNull { it.number == 6 }?.bytes?.let(::fields) ?: return null
        val title = text(scene.firstOrNull { it.number == 3 }?.bytes).orEmpty()
        val background = color(text(scene.firstOrNull { it.number == 4 }?.bytes))
        val body = scene.firstOrNull { it.number == 2026 }?.bytes?.let(::fields) ?: return null
        val kind = body.firstOrNull()?.takeIf { it.bytes != null } ?: return null
        if (kind.number in SKIPPED_SCENES) return null

        val runs = ArrayList<Run>()
        val covers = LinkedHashSet<String>()
        var count: Long? = null
        val content = fields(kind.bytes!!) ?: return null
        // The minutes: the one number a scene carries bare, as its first field.
        if (kind.number == 21) count = content.firstOrNull { it.number == 1 && it.bytes == null }?.varint
        for (field in content) walk(field, "${kind.number}", runs, covers)

        val seen = HashSet<String>()
        val lines = runs.filter { run ->
            val c = run.color
            run.style != 0 &&
                // Instructions for gestures Square does not have, in white.
                c != 0xFFFFFFFFL &&
                // Hidden under the story's own background.
                c != background && c != 0xFF1F1F1FL && c != 0xFF121212L &&
                // The pieces of a clock drawn one digit at a time; the whole
                // time is said again in a sentence.
                !(run.style <= 3 && run.text.trim().length <= 2) &&
                run.text.isNotBlank() &&
                seen.add(run.text)
        }
        if (lines.isEmpty() && count == null) return null

        val blocks = ArrayList<Block>()
        count?.let { blocks += Block.Count(it) }
        var place = 1
        var i = 0
        while (i < lines.size) {
            val run = lines[i]
            val next = lines.getOrNull(i + 1)
            // Badges for places the next lines hold: "n. 1", "n. 2"...
            if (rankOf(run.text) != null && next != null && rankOf(next.text) != null) {
                i++
                continue
            }
            // "1", "Scusa", "Izi": a place in a ranking and what holds it,
            // counted from one so a bare number elsewhere is not taken for one.
            if (run.text.trim() == place.toString() && next != null && rankOf(next.text) == null) {
                val after = lines.getOrNull(i + 2)
                val detail = after?.takeIf {
                    it.style >= next.style && rankOf(it.text) == null && it.text.length < 60
                }
                blocks += Block.Row(place.toString(), next.text, detail?.text, next.box)
                place++
                i += if (detail != null) 3 else 2
                continue
            }
            blocks += Block.Line(run.text, run.style, run.color, run.weight, run.width, run.centered, run.box)
            i++
        }
        // A handful of covers is a picture of the story; dozens are a collage
        // that only works animated, and the song's own cover says it better.
        if (covers.size in 1..6) blocks += Block.Covers(covers.toList())

        return Story(
            id = id,
            title = title,
            accent = lines.firstNotNullOfOrNull { it.color },
            blocks = blocks,
            song = song(layout),
            ground = background,
            background = animation(kind.bytes),
            audio = layout.firstOrNull { it.number == 7 }?.bytes?.let(::fields)
                ?.firstOrNull { it.number == 1 }?.bytes?.let(::text)
                ?.takeIf { it.startsWith("https://") },
        )
    }

    /** The number in "1", "#1", "n. 1" or "N. 1", or null. */
    private fun rankOf(text: String): Int? =
        Regex("^(?:#|[nN]\\.\\s?)?(\\d{1,2})$").find(text.trim())?.groupValues?.get(1)?.toIntOrNull()

    private fun walk(field: Field, parent: String, runs: MutableList<Run>, covers: MutableSet<String>) {
        val path = "$parent/${field.number}"
        if (path in SKIPPED) return
        val bytes = field.bytes ?: return
        text(bytes)?.let { string ->
            if (string.startsWith("https://i.scdn.co/image/")) {
                covers += string; return
            }
            // A plain string that also parses as a message is still a string
            // when it reads as words; short ASCII can look like either.
            if (fields(bytes) == null || string.length > 3 && string.contains(' ')) return
        }
        val message = fields(bytes) ?: return
        if (message.isEmpty()) return
        // A sentence with blanks, and the words that fill them.
        val template = message.firstOrNull { it.number == 1 }?.bytes?.let(::fields)?.let(::run)
        if (template != null && template.text.contains("$1")) {
            var sentence = template.text
            message.filter { it.number == 2 }.mapNotNull { it.bytes?.let(::fields)?.let(::run) }
                .forEachIndexed { n, part -> sentence = sentence.replace("$${n + 1}", part.text) }
            // Its alignment in 3: 3 centred, the rest from the start.
            val align = message.firstOrNull { it.number == 3 && it.bytes == null }?.varint
            runs += template.copy(text = sentence, centered = align == null || align == 3L)
            return
        }
        // A line in its frame: alignment in 4 (2 centred, 1 from the start),
        // the pill behind it in 7.
        if (template != null) {
            val align = message.firstOrNull { it.number == 4 && it.bytes == null }?.varint
            val box = message.firstOrNull { it.number == 7 }?.bytes?.let(::fields)?.let(::pill)
            runs += template.copy(centered = align != 1L, box = box)
            return
        }
        run(message)?.let { runs += it; return }
        for (child in message) walk(child, path, runs, covers)
    }

    /**
     * The scene's background animation: the first Rive file under it named a
     * background (or, failing that, the first at all), with its pictures.
     *
     * An animation is a message with the file's URL in field 1 and its
     * pictures in field 3, each a name in 1 and, in 2, a message holding the
     * URL in 7.
     */
    private fun animation(scene: ByteArray): Animation? {
        val found = ArrayList<Animation>()
        fun look(bytes: ByteArray, depth: Int) {
            if (depth > 12) return
            val message = fields(bytes) ?: return
            val url = text(message.firstOrNull { it.number == 1 }?.bytes)
            if (url != null && url.startsWith("https://") && url.endsWith(".riv")) {
                val images = message.filter { it.number == 3 }.mapNotNull { entry ->
                    val pair = entry.bytes?.let(::fields) ?: return@mapNotNull null
                    val name = text(pair.firstOrNull { it.number == 1 }?.bytes) ?: return@mapNotNull null
                    val holder = pair.firstOrNull { it.number == 2 }?.bytes?.let(::fields)
                    val image = text(holder?.firstOrNull { it.number == 7 }?.bytes)
                        ?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
                    name to image
                }.toMap()
                found += Animation(url, images)
                return
            }
            for (field in message) {
                val child = field.bytes ?: continue
                if (text(child)?.startsWith("http") == true) continue
                look(child, depth + 1)
            }
        }
        look(scene, 0)
        return found.firstOrNull { "background" in it.url } ?: found.firstOrNull()
    }

    private fun song(layout: List<Field>): Song? {
        val playback = layout.firstOrNull { it.number == 7 }?.bytes?.let(::fields) ?: return null
        val track = playback.firstOrNull { it.number == 7 }?.bytes?.let(::fields) ?: return null
        val uri = text(track.firstOrNull { it.number == 3 }?.bytes) ?: return null
        if (!uri.startsWith("spotify:track:")) return null
        return Song(
            uri = uri,
            name = text(track.firstOrNull { it.number == 1 }?.bytes).orEmpty(),
            artist = text(track.firstOrNull { it.number == 2 }?.bytes).orEmpty(),
            cover = text(track.firstOrNull { it.number == 4 }?.bytes),
        )
    }

    /**
     * The banner Spotify's app puts at the top of its Wrapped chip, in the
     * order its layers are drawn over the intro's light: the moving grain,
     * and the edge that runs round it. Not in any answer Square
     * reads; these are the addresses Spotify's app fetched them from for
     * 2026's Wrapped.
     */
    private const val BANNER = "https://campaigns-service.spotifycdn.com/wrapped-2026/entrypoints/rive/"
    private const val GRAIN =
        "https://campaigns-service.spotifycdn.com/wrapped-2026/images/image-texture-grain-a8c435ed98eabaa31bf7d72407a41495.webp"
    val banner: List<Animation> = listOf(
        Animation(BANNER + "home-banner-grain-62f667f3249392bdb8560588aa7795bb.riv", mapOf("textureGrain" to GRAIN)),
        Animation(BANNER + "home-banner-stroke-fullbleed-db2b9d8b534a0a02694253745ac88b38.riv", emptyMap()),
    )

    private const val TAG = "SpotifyWrapped"
}
