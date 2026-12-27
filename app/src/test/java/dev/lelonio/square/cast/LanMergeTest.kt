package dev.lelonio.square.cast

import dev.lelonio.square.data.ConnectDevice
import dev.lelonio.square.data.DeviceDto
import dev.lelonio.square.data.RemoteDevice
import dev.lelonio.square.data.connectDevices
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanMergeTest {

    @Test
    fun mergesCastSonosAndDlnaWhileDeduplicatingExistingConnectDevices() {
        val cluster = listOf(
            RemoteDevice("phone", "Square", "Smartphone", 0, active = true, isThisPhone = true),
            RemoteDevice("sonos-lr", "Living Room", "Speaker", 0, active = false, isThisPhone = false),
            RemoteDevice("sonos-arc-id", "Sonos System", "Speaker", 0, active = true, isThisPhone = false),
        )
        val web = listOf(
            DeviceDto(id = "nest-hub", name = "Kitchen Display", type = "CastVideo"),
        )
        val lan = listOf(
            LanDevice(
                id = "sonos:RINCON_1",
                name = "Living Room",
                host = "192.168.1.10",
                port = 1400,
                kind = LanKind.SONOS,
                deviceType = "Speaker",
                subtitle = "Sonos",
            ),
            LanDevice(
                id = "zeroconf:192.168.1.15:1400",
                name = "sonosRINCON_38420BE393F301400",
                host = "192.168.1.15",
                port = 1400,
                kind = LanKind.ZEROCONF,
                deviceType = "Speaker",
                subtitle = "Sonos",
                spotifyDeviceId = "sonos-arc-id",
            ),
            LanDevice(
                id = "sonos:RINCON_GROUP",
                name = "Living Room + Kitchen",
                host = "192.168.1.10",
                port = 1400,
                kind = LanKind.SONOS,
                deviceType = "Speaker",
                subtitle = "Sonos Group (2 rooms)",
                isGroup = true,
            ),
            LanDevice(
                id = "cast:abc",
                name = "Kitchen Display",
                host = "192.168.1.20",
                port = 8009,
                kind = LanKind.CAST,
                deviceType = "CastVideo",
                subtitle = "Google Cast",
            ),
            LanDevice(
                id = "cast:def",
                name = "Bedroom Speaker",
                host = "192.168.1.21",
                port = 8009,
                kind = LanKind.CAST,
                deviceType = "CastAudio",
                subtitle = "Google Cast",
            ),
            LanDevice(
                id = "dlna:xyz",
                name = "AVR-X1700H",
                host = "192.168.1.30",
                port = 8080,
                kind = LanKind.DLNA,
                deviceType = "Speaker",
                subtitle = "DLNA / UPnP",
            ),
        )

        val merged = connectDevices(cluster, web, hiddenId = null, lan = lan)
        val ids = merged.map { it.id }

        assertFalse("sonos:RINCON_1" in ids)
        assertFalse("zeroconf:192.168.1.15:1400" in ids)
        assertFalse("cast:abc" in ids)

        assertTrue("sonos:RINCON_GROUP" in ids)
        assertTrue("cast:def" in ids)
        assertTrue("dlna:xyz" in ids)

        val bedroom = merged.single { it.id == "cast:def" }
        assertEquals(ConnectDevice.Source.LAN, bedroom.source)
        assertEquals("Google Cast", bedroom.subtitle)
    }

    @Test
    fun computesMd5AndExtractsDeviceAuthToken() {
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", CastV2Client.md5Hex(""))
        assertEquals("tok_abc123", CastV2Client.extractAccessToken("""{"accessToken":"tok_abc123","expiresIn":3600}"""))
    }
}
