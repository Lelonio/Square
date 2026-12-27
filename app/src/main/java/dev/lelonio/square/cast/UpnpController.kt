package dev.lelonio.square.cast

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class UpnpTrackMeta(
    val title: String,
    val artist: String,
    val album: String = "",
    val artworkUrl: String? = null,
    val durationMs: Long = 0L,
    val mimeType: String = "audio/mpeg",
)

data class UpnpPositionInfo(
    val positionMs: Long,
    val durationMs: Long,
    val trackUri: String?,
)

/**
 * SOAP 1.1 AVTransport + RenderingControl controller for Sonos and DLNA/UPnP renderers.
 */
object UpnpController {
    private const val TAG = "UpnpController"
    private const val AV_SERVICE = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RC_SERVICE = "urn:schemas-upnp-org:service:RenderingControl:1"

    private val http = OkHttpClient.Builder()
        .connectTimeout(3000, TimeUnit.MILLISECONDS)
        .readTimeout(4000, TimeUnit.MILLISECONDS)
        .writeTimeout(3000, TimeUnit.MILLISECONDS)
        .build()

    /**
     * Builds DIDL-Lite XML with dc:title, upnp:artist, upnp:album, upnp:albumArtURI, and
     * protocolInfo so the Sonos app and DLNA displays render full Now Playing metadata.
     */
    fun buildDidlLite(streamUrl: String, meta: UpnpTrackMeta): String {
        val durAttr = if (meta.durationMs > 0L) """ duration="${formatUpnpTime(meta.durationMs)}"""" else ""
        val artTag = meta.artworkUrl?.takeIf { it.isNotBlank() }?.let {
            "<upnp:albumArtURI>${LanXml.escapeXml(it)}</upnp:albumArtURI>"
        }.orEmpty()
        return buildString {
            append("""<DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/">""")
            append("""<item id="square-track" parentID="0" restricted="1">""")
            append("<dc:title>${LanXml.escapeXml(meta.title)}</dc:title>")
            append("<upnp:artist>${LanXml.escapeXml(meta.artist)}</upnp:artist>")
            if (meta.album.isNotBlank()) {
                append("<upnp:album>${LanXml.escapeXml(meta.album)}</upnp:album>")
            }
            append(artTag)
            append("<upnp:class>object.item.audioItem.musicTrack</upnp:class>")
            append("""<res protocolInfo="http-get:*:${LanXml.escapeXml(meta.mimeType)}:DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000"$durAttr>${LanXml.escapeXml(streamUrl)}</res>""")
            append("</item></DIDL-Lite>")
        }
    }

    suspend fun playStream(
        device: LanDevice,
        streamUrl: String,
        meta: UpnpTrackMeta,
    ): Boolean = withContext(Dispatchers.IO) {
        val avUrl = device.avTransportUrl ?: return@withContext false
        val didl = buildDidlLite(streamUrl, meta)
        val setBody = """
            <u:SetAVTransportURI xmlns:u="$AV_SERVICE">
              <InstanceID>0</InstanceID>
              <CurrentURI>${LanXml.escapeXml(streamUrl)}</CurrentURI>
              <CurrentURIMetaData>${LanXml.escapeXml(didl)}</CurrentURIMetaData>
            </u:SetAVTransportURI>
        """.trimIndent()
        if (soapCall(avUrl, AV_SERVICE, "SetAVTransportURI", setBody) == null) {
            return@withContext false
        }
        play(device)
    }

    suspend fun play(device: LanDevice): Boolean = withContext(Dispatchers.IO) {
        val avUrl = device.avTransportUrl ?: return@withContext false
        val body = """
            <u:Play xmlns:u="$AV_SERVICE">
              <InstanceID>0</InstanceID>
              <Speed>1</Speed>
            </u:Play>
        """.trimIndent()
        soapCall(avUrl, AV_SERVICE, "Play", body) != null
    }

    suspend fun pause(device: LanDevice): Boolean = withContext(Dispatchers.IO) {
        val avUrl = device.avTransportUrl ?: return@withContext false
        val body = """
            <u:Pause xmlns:u="$AV_SERVICE">
              <InstanceID>0</InstanceID>
            </u:Pause>
        """.trimIndent()
        soapCall(avUrl, AV_SERVICE, "Pause", body) != null
    }

    suspend fun stop(device: LanDevice): Boolean = withContext(Dispatchers.IO) {
        val avUrl = device.avTransportUrl ?: return@withContext false
        val body = """
            <u:Stop xmlns:u="$AV_SERVICE">
              <InstanceID>0</InstanceID>
            </u:Stop>
        """.trimIndent()
        soapCall(avUrl, AV_SERVICE, "Stop", body) != null
    }

    suspend fun seek(device: LanDevice, positionMs: Long): Boolean = withContext(Dispatchers.IO) {
        val avUrl = device.avTransportUrl ?: return@withContext false
        val target = formatUpnpTime(positionMs.coerceAtLeast(0L))
        val body = """
            <u:Seek xmlns:u="$AV_SERVICE">
              <InstanceID>0</InstanceID>
              <Unit>REL_TIME</Unit>
              <Target>$target</Target>
            </u:Seek>
        """.trimIndent()
        soapCall(avUrl, AV_SERVICE, "Seek", body) != null
    }

    suspend fun getPositionInfo(device: LanDevice): UpnpPositionInfo? = withContext(Dispatchers.IO) {
        val avUrl = device.avTransportUrl ?: return@withContext null
        val body = """
            <u:GetPositionInfo xmlns:u="$AV_SERVICE">
              <InstanceID>0</InstanceID>
            </u:GetPositionInfo>
        """.trimIndent()
        val resp = soapCall(avUrl, AV_SERVICE, "GetPositionInfo", body) ?: return@withContext null
        parsePositionInfo(resp)
    }

    suspend fun getVolume(device: LanDevice): Int? = withContext(Dispatchers.IO) {
        val rcUrl = device.renderingControlUrl ?: return@withContext null
        val body = """
            <u:GetVolume xmlns:u="$RC_SERVICE">
              <InstanceID>0</InstanceID>
              <Channel>Master</Channel>
            </u:GetVolume>
        """.trimIndent()
        val resp = soapCall(rcUrl, RC_SERVICE, "GetVolume", body) ?: return@withContext null
        extractTag(resp, "CurrentVolume")?.toIntOrNull()
    }

    suspend fun setVolume(device: LanDevice, volume0To100: Int): Boolean = withContext(Dispatchers.IO) {
        val rcUrl = device.renderingControlUrl ?: return@withContext false
        val clamped = volume0To100.coerceIn(0, 100)
        val body = """
            <u:SetVolume xmlns:u="$RC_SERVICE">
              <InstanceID>0</InstanceID>
              <Channel>Master</Channel>
              <DesiredVolume>$clamped</DesiredVolume>
            </u:SetVolume>
        """.trimIndent()
        soapCall(rcUrl, RC_SERVICE, "SetVolume", body) != null
    }

    internal fun formatUpnpTime(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L)) / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return "%d:%02d:%02d".format(h, m, s)
    }

    internal fun parseUpnpTime(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.trim().substringBefore('.').split(':')
        if (parts.size != 3) return 0L
        val h = parts[0].toLongOrNull() ?: return 0L
        val m = parts[1].toLongOrNull() ?: return 0L
        val s = parts[2].toLongOrNull() ?: return 0L
        return ((h * 3600L) + (m * 60L) + s) * 1000L
    }

    internal fun parsePositionInfo(xml: String): UpnpPositionInfo = UpnpPositionInfo(
        positionMs = parseUpnpTime(extractTag(xml, "RelTime")),
        durationMs = parseUpnpTime(extractTag(xml, "TrackDuration")),
        trackUri = extractTag(xml, "TrackURI")?.takeIf { it.isNotBlank() },
    )

    private fun extractTag(xml: String, tag: String): String? =
        Regex("""<$tag>([\s\S]*?)</$tag>""").find(xml)?.groupValues?.get(1)?.trim()

    private fun soapCall(controlUrl: String, serviceType: String, action: String, innerBody: String): String? {
        val envelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                $innerBody
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val req = Request.Builder()
            .url(controlUrl)
            .header("SOAPACTION", "\"$serviceType#$action\"")
            .post(envelope.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "SOAP $action failed (${resp.code}) on $controlUrl")
                    return null
                }
                resp.body?.string().orEmpty()
            }
        }.onFailure { Log.w(TAG, "SOAP $action error on $controlUrl: $it") }.getOrNull()
    }
}
