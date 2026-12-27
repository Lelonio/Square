package dev.lelonio.square.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanXmlTest {

    @Test
    fun parsesSsdpLocationCaseInsensitively() {
        val pkt = """
            HTTP/1.1 200 OK
            CACHE-CONTROL: max-age = 1800
            location: http://192.168.1.42:1400/xml/device_description.xml
            ST: urn:schemas-upnp-org:device:ZonePlayer:1
        """.trimIndent()
        assertEquals(
            "http://192.168.1.42:1400/xml/device_description.xml",
            LanXml.parseSsdpLocation(pkt),
        )
    }

    @Test
    fun parsesSonosDeviceDescriptionAndResolvesControlUrls() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <friendlyName>192.168.1.42 - Sonos Era 100</friendlyName>
                <roomName>Living Room</roomName>
                <manufacturer>Sonos, Inc.</manufacturer>
                <modelName>Sonos Era 100</modelName>
                <UDN>uuid:RINCON_AAA111001400</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ZoneGroupTopology:1</serviceType>
                    <controlURL>/ZoneGroupTopology/Control</controlURL>
                  </service>
                </serviceList>
                <deviceList>
                  <device>
                    <serviceList>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                        <controlURL>/MediaRenderer/AVTransport/Control</controlURL>
                      </service>
                      <service>
                        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                        <controlURL>/MediaRenderer/RenderingControl/Control</controlURL>
                      </service>
                    </serviceList>
                  </device>
                </deviceList>
              </device>
            </root>
        """.trimIndent()

        val desc = LanXml.parseUpnpDescription(xml, "http://192.168.1.42:1400/xml/device_description.xml")
        assertNotNull(desc)
        assertTrue(desc!!.isSonos)
        assertEquals("Living Room", desc.roomName)
        assertEquals("RINCON_AAA111001400", desc.udn)
        assertEquals("http://192.168.1.42:1400/MediaRenderer/AVTransport/Control", desc.avTransportUrl)
        assertEquals("http://192.168.1.42:1400/MediaRenderer/RenderingControl/Control", desc.renderingControlUrl)
        assertEquals("http://192.168.1.42:1400/ZoneGroupTopology/Control", desc.zoneTopologyUrl)
    }

    @Test
    fun parsesSonosZoneGroupTopologyAndHidesBondedInvisibleSatellites() {
        val soap = """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:GetZoneGroupStateResponse xmlns:u="urn:schemas-upnp-org:service:ZoneGroupTopology:1">
                  <CurrentZoneGroupState>&lt;ZoneGroupState&gt;&lt;ZoneGroups&gt;&lt;ZoneGroup Coordinator="RINCON_1" ID="RINCON_1:1"&gt;&lt;ZoneGroupMember UUID="RINCON_1" Location="http://192.168.1.10:1400/xml/device_description.xml" ZoneName="Living Room" /&gt;&lt;ZoneGroupMember UUID="RINCON_SUB" Location="http://192.168.1.11:1400/xml/device_description.xml" ZoneName="Living Room" Invisible="1" /&gt;&lt;ZoneGroupMember UUID="RINCON_2" Location="http://192.168.1.12:1400/xml/device_description.xml" ZoneName="Kitchen" /&gt;&lt;/ZoneGroup&gt;&lt;/ZoneGroups&gt;&lt;/ZoneGroupState&gt;</CurrentZoneGroupState>
                </u:GetZoneGroupStateResponse>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val groups = LanXml.parseZoneGroupState(soap)
        assertEquals(1, groups.size)
        val g = groups[0]
        assertEquals("RINCON_1", g.coordinatorUuid)
        assertEquals("Living Room + Kitchen", g.displayName)
        assertEquals(listOf("Living Room", "Kitchen"), g.memberNames)
        assertTrue("RINCON_SUB" in g.memberUuids)
    }

    @Test
    fun classifiesCastCapabilities() {
        assertEquals("CastVideo", LanXml.castDeviceType(0x05, "Chromecast"))
        assertEquals("CastAudio", LanXml.castDeviceType(0x04, "Nest Audio"))
        assertEquals("CastAudio", LanXml.castDeviceType(1 shl 11, "Google Cast Group"))
        assertTrue(LanXml.isCastGroup(1 shl 11, "Home"))
        assertFalse(LanXml.isCastGroup(0x04, "Nest Audio"))
    }
}
