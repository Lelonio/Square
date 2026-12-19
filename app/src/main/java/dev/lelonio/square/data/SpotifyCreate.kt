package dev.lelonio.square.data

import android.util.Log
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * What Spotify's "Create" menu makes beyond a plain playlist, through the same
 * endpoints its Android app (9.2) calls, as the engine's session:
 *
 * - a Blend: an invitation link, the Blend itself made by whoever accepts it;
 * - a playlist others can add to: a link that makes its holder a contributor;
 * - a mixed playlist: one Spotify plays with transitions it works out itself.
 *
 * A Blend link or a contributor link opened in Square is accepted here too.
 */
object SpotifyCreate {
    private const val TAG = "SpotifyCreate"

    /** How long a contributor link stays good: Spotify's app asks for a week. */
    private const val INVITE_TTL_MS = 7L * 24 * 60 * 60 * 1000

    /** `PermissionLevel.CONTRIBUTOR` in playlist_permission.proto. */
    private const val CONTRIBUTOR = 3

    /** A link inviting someone to make a Blend with this account, or null. */
    suspend fun blendInvite(): String? = io("blend invite") {
        val body = NativeBridge.spclient("POST", "/blend-invitation/v1/generate")
        JSONObject(body).optString("invite").takeIf { it.startsWith("https://") }
    }

    /** The token in a Blend invitation link ("open.spotify.com/blend/taste-match/…"). */
    fun blendTokenIn(text: String?): String? =
        text?.let { Regex("""blend/taste-match/([A-Za-z0-9]{8,})""").find(it)?.groupValues?.get(1) }

    /** Accepts a Blend invitation: the Blend is made, or joined. */
    suspend fun joinBlend(token: String): Boolean =
        io("blend join") { NativeBridge.spclient("PUT", "/blend-invitation/v2/join/$token"); true } ?: false

    /**
     * A link that makes whoever opens it a contributor to [playlistUri]: the
     * playlist's own address with the grant's token, as Spotify's app shares it.
     */
    suspend fun contributorLink(playlistUri: String): String? = io("contributor link") {
        val id = playlistUri.removePrefix("spotify:playlist:")
        val options = message(1, varintField(2, CONTRIBUTOR.toLong())) + varintField(2, INVITE_TTL_MS)
        val reply = NativeBridge.spclientBytes(
            "POST",
            "/playlist-permission/v1/playlist/$id/permission-grant",
            options,
            "Content-Type: application/x-protobuf",
        )
        // PermissionGrant: the token is field 1.
        val token = stringField(reply, 1) ?: return@io null
        "https://open.spotify.com/playlist/$id?pt=$token"
    }

    /** The contributor token on a playlist link (`?pt=`), with the playlist it is for. */
    fun contributorInviteIn(uri: android.net.Uri?): Pair<String, String>? {
        val token = uri?.getQueryParameter("pt")?.takeIf { it.isNotEmpty() } ?: return null
        val playlist = SpotifyLink.parse(uri)?.takeIf { it.startsWith("spotify:playlist:") } ?: return null
        return playlist to token
    }

    /** Accepts a contributor link: this account can add to the playlist from now on. */
    suspend fun claimContributor(playlistUri: String, token: String): Boolean = io("contributor claim") {
        val id = playlistUri.removePrefix("spotify:playlist:")
        NativeBridge.spclientBytes(
            "POST",
            "/playlist-permission/v1/playlist/$id/permission-grant/token/$token/claim",
            ByteArray(0),
            "Content-Type: application/x-protobuf",
        )
        true
    } ?: false

    /**
     * Mixes [playlistUri] as Spotify's app does, or stops mixing it: the
     * playlist's `mix-state` signal, seen through its `mix` lens, carrying a
     * SetMixState. Spotify works the transitions out on its side.
     */
    suspend fun setMixed(playlistUri: String, mixed: Boolean): Boolean = io("mix state") {
        val id = playlistUri.removePrefix("spotify:playlist:")
        // Signal { identifier, data = SignalData { lens_identifier }, client_payload = SetMixState { mixed } }
        val signal = stringField(1, "mix-state") +
            message(2, stringField(1, "mix")) +
            message(3, if (mixed) varintField(1, 1) else ByteArray(0))
        // ListSignals { emitted_signals }
        val reply = NativeBridge.spclientBytes(
            "POST",
            "/playlist/v2/playlist/$id/signals",
            message(2, signal),
            "Content-Type: application/x-protobuf\nspotify-apply-lenses: mix",
        )
        // The list as it is now: its format attributes say whether it is mixed.
        val now = String(reply, Charsets.ISO_8859_1).contains("mix\u0012${if (mixed) "\u0004true" else "\u0005false"}")
        if (!now) Log.w(TAG, "mix state of $playlistUri asked $mixed, not seen in the answer")
        now
    } ?: false

    private suspend fun <T> io(what: String, block: () -> T?): T? = withContext(Dispatchers.IO) {
        runCatching(block).onFailure { Log.w(TAG, "$what: ${it.message}") }.getOrNull()
    }

    // The few protobuf pieces these requests need.

    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while (true) {
            if (v and 0x7fL.inv() == 0L) {
                out.write(v.toInt())
                return out.toByteArray()
            }
            out.write(((v and 0x7f) or 0x80).toInt())
            v = v ushr 7
        }
    }

    private fun varintField(number: Int, value: Long): ByteArray = varint((number shl 3).toLong()) + varint(value)

    private fun message(number: Int, bytes: ByteArray): ByteArray =
        varint(((number shl 3) or 2).toLong()) + varint(bytes.size.toLong()) + bytes

    private fun stringField(number: Int, text: String): ByteArray = message(number, text.toByteArray())

    /** The first length-delimited field [number] at the top of [bytes], as text. */
    private fun stringField(bytes: ByteArray, number: Int): String? {
        var i = 0
        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                val b = bytes[i++].toInt() and 0xff
                result = result or ((b and 0x7f).toLong() shl shift)
                if (b and 0x80 == 0) return result
                shift += 7
            }
        }
        while (i < bytes.size) {
            val key = readVarint()
            when ((key and 7).toInt()) {
                0 -> readVarint()
                1 -> i += 8
                5 -> i += 4
                2 -> {
                    val length = readVarint().toInt()
                    if ((key ushr 3).toInt() == number) return String(bytes, i, length)
                    i += length
                }
                else -> return null
            }
        }
        return null
    }
}
