package dev.lelonio.square.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanProtocolTest {

    @Test
    fun castProtobufRoundTripsWireMessage() {
        val original = CastWireMessage(
            protocolVersion = 0,
            sourceId = "sender-0",
            destinationId = "receiver-0",
            namespace = "urn:x-cast:com.spotify.chromecast.secure.v1",
            payloadUtf8 = """{"type":"getInfo","payload":{"remoteName":"Living Room"}}""",
        )
        val encoded = CastProtobuf.encode(original)
        val decoded = CastProtobuf.decode(encoded)
        assertNotNull(decoded)
        assertEquals(original, decoded)
    }

    @Test
    fun buildsEscapedDidlLiteWithSonosMetadata() {
        val didl = UpnpController.buildDidlLite(
            streamUrl = "http://192.168.1.50:8765/stream?id=1&fmt=mp3",
            meta = UpnpTrackMeta(
                title = "Rock & Roll",
                artist = "Daft Punk",
                album = "Homework",
                artworkUrl = "https://i.scdn.co/image/abc?w=640&h=640",
                durationMs = 225_000L,
                mimeType = "audio/mpeg",
            ),
        )
        assertTrue(didl.contains("<dc:title>Rock &amp; Roll</dc:title>"))
        assertTrue(didl.contains("<upnp:artist>Daft Punk</upnp:artist>"))
        assertTrue(didl.contains("<upnp:album>Homework</upnp:album>"))
        assertTrue(didl.contains("<upnp:albumArtURI>https://i.scdn.co/image/abc?w=640&amp;h=640</upnp:albumArtURI>"))
        assertTrue(didl.contains("""duration="0:03:45""""))
        assertTrue(didl.contains("http://192.168.1.50:8765/stream?id=1&amp;fmt=mp3"))
    }

    @Test
    fun parsesUpnpPositionInfoResponse() {
        val xml = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                  <TrackDuration>0:04:12</TrackDuration>
                  <RelTime>0:01:30</RelTime>
                  <TrackURI>http://192.168.1.50:8765/track.mp3</TrackURI>
                </u:GetPositionInfoResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val info = UpnpController.parsePositionInfo(xml)
        assertEquals(90_000L, info.positionMs)
        assertEquals(252_000L, info.durationMs)
        assertEquals("http://192.168.1.50:8765/track.mp3", info.trackUri)
    }
}
