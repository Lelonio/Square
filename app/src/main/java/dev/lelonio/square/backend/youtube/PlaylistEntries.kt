package dev.lelonio.square.backend.youtube

import java.util.concurrent.ConcurrentHashMap

/**
 * What YouTube calls the entries of its playlists.
 *
 * It removes and moves an entry, not a song, and a song can be in a list more
 * than once: with one entry kept for each song, the last of them stood for all,
 * and moving the upper of two moved the lower.
 */
internal class PlaylistEntries {
    /** An entry by its [id], and the video YouTube has in it. */
    data class Entry(val videoId: String, val id: String)

    /** By "playlist/video", in the list's own order. */
    private val held = ConcurrentHashMap<String, List<Entry>>()

    /**
     * What [playlistId] holds, read just now: each entry with the id of the
     * song shown for it, which is another than its own where it is a video.
     */
    fun read(playlistId: String, rows: List<Pair<Entry, String>>) {
        val byVideo = LinkedHashMap<String, MutableList<Entry>>()
        rows.forEach { (entry, shownId) ->
            setOf(entry.videoId, shownId).forEach { byVideo.getOrPut(it) { mutableListOf() }.add(entry) }
        }
        forget(playlistId)
        byVideo.forEach { (videoId, entries) -> held["$playlistId/$videoId"] = entries }
    }

    /** The entries of [videoId], a song or a video, in the list's order. */
    fun of(playlistId: String, videoId: String): List<Entry> = held["$playlistId/$videoId"].orEmpty()

    /** [gone] have been taken out of the list. */
    fun remove(playlistId: String, gone: List<Entry>) {
        held.keys.filter { it.startsWith("$playlistId/") }.forEach { key ->
            held.computeIfPresent(key) { _, entries -> (entries - gone.toSet()).ifEmpty { null } }
        }
    }

    /** Its order has changed: read again when next needed. */
    fun forget(playlistId: String) {
        held.keys.removeAll { it.startsWith("$playlistId/") }
    }
}
