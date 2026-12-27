package dev.lelonio.square.cast

import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory

internal data class UpnpDescription(
    val friendlyName: String,
    val roomName: String?,
    val udn: String,
    val manufacturer: String,
    val modelName: String,
    val avTransportUrl: String?,
    val renderingControlUrl: String?,
    val zoneTopologyUrl: String?,
) {
    val isSonos: Boolean
        get() = manufacturer.contains("sonos", ignoreCase = true) ||
            modelName.contains("sonos", ignoreCase = true) ||
            zoneTopologyUrl != null
}

internal data class SonosGroup(
    val coordinatorUuid: String,
    val coordinatorLocation: String,
    val coordinatorName: String,
    val memberNames: List<String>,
    val memberUuids: Set<String>,
) {
    val displayName: String
        get() = when {
            memberNames.size <= 1 -> coordinatorName
            memberNames.size == 2 -> "${memberNames[0]} + ${memberNames[1]}"
            else -> "$coordinatorName + ${memberNames.size - 1}"
        }
}

internal object LanXml {
    private val headerLine = Regex("""^([^:\r\n]+):\s*(.+?)\s*$""", RegexOption.MULTILINE)
    private val zoneStateTag = Regex("""<CurrentZoneGroupState>([\s\S]*?)</CurrentZoneGroupState>""")

    fun parseSsdpHeader(packet: String, name: String): String? =
        headerLine.findAll(packet)
            .firstOrNull { it.groupValues[1].equals(name, ignoreCase = true) }
            ?.groupValues?.get(2)
            ?.trim()

    fun parseSsdpLocation(packet: String): String? = parseSsdpHeader(packet, "LOCATION")

    fun resolveRelativeUrl(baseUrl: String, path: String): String {
        val trimmed = path.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        return runCatching { URI(baseUrl).resolve(trimmed).toString() }.getOrElse {
            val base = URI(baseUrl)
            val portPart = if (base.port > 0) ":${base.port}" else ""
            val slashPath = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
            "${base.scheme}://${base.host}$portPart$slashPath"
        }
    }

    fun parseUpnpDescription(xml: String, baseUrl: String): UpnpDescription? {
        val doc = parseDom(xml) ?: return null
        val rootDevice = firstChildElementByLocalName(doc.documentElement, "device") ?: return null
        val friendlyName = textOf(rootDevice, "friendlyName")?.takeIf { it.isNotBlank() } ?: return null
        val roomName = textOf(rootDevice, "roomName")?.takeIf { it.isNotBlank() }
        val udn = textOf(rootDevice, "UDN")?.removePrefix("uuid:")?.trim().orEmpty()
        val manufacturer = textOf(rootDevice, "manufacturer").orEmpty()
        val modelName = textOf(rootDevice, "modelName").orEmpty()

        var avTransport: String? = null
        var renderingControl: String? = null
        var zoneTopology: String? = null

        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val el = services.item(i) as? Element ?: continue
            val type = textOf(el, "serviceType").orEmpty()
            val control = textOf(el, "controlURL")?.takeIf { it.isNotBlank() } ?: continue
            val resolved = resolveRelativeUrl(baseUrl, control)
            when {
                type.contains("AVTransport", ignoreCase = true) && avTransport == null ->
                    avTransport = resolved
                type.contains("RenderingControl", ignoreCase = true) && renderingControl == null ->
                    renderingControl = resolved
                type.contains("ZoneGroupTopology", ignoreCase = true) && zoneTopology == null ->
                    zoneTopology = resolved
            }
        }

        return UpnpDescription(
            friendlyName = friendlyName,
            roomName = roomName,
            udn = udn,
            manufacturer = manufacturer,
            modelName = modelName,
            avTransportUrl = avTransport,
            renderingControlUrl = renderingControl,
            zoneTopologyUrl = zoneTopology,
        )
    }

    fun parseZoneGroupState(soapOrXml: String): List<SonosGroup> {
        val rawInner = zoneStateTag.find(soapOrXml)?.groupValues?.get(1)?.let(::unescapeXml)
            ?: soapOrXml
        val doc = parseDom(rawInner) ?: return emptyList()
        val groups = doc.getElementsByTagName("ZoneGroup")
        val result = mutableListOf<SonosGroup>()

        for (i in 0 until groups.length) {
            val group = groups.item(i) as? Element ?: continue
            val coordinatorUuid = group.getAttribute("Coordinator").trim()
            if (coordinatorUuid.isEmpty()) continue

            val members = group.getElementsByTagName("ZoneGroupMember")
            var coordinatorLocation: String? = null
            var coordinatorName: String? = null
            val visibleNames = mutableListOf<String>()
            val allUuids = mutableSetOf<String>()

            for (j in 0 until members.length) {
                val member = members.item(j) as? Element ?: continue
                val uuid = member.getAttribute("UUID").trim()
                if (uuid.isNotEmpty()) allUuids += uuid
                val invisible = member.getAttribute("Invisible") == "1"
                val zoneName = member.getAttribute("ZoneName").trim()
                val location = member.getAttribute("Location").trim()
                if (uuid == coordinatorUuid) {
                    coordinatorLocation = location
                    coordinatorName = zoneName
                }
                if (!invisible && zoneName.isNotEmpty()) {
                    if (zoneName !in visibleNames) visibleNames += zoneName
                }
            }

            val loc = coordinatorLocation?.takeIf { it.isNotBlank() } ?: continue
            val name = coordinatorName?.takeIf { it.isNotBlank() }
                ?: visibleNames.firstOrNull()
                ?: continue
            // Ensure coordinator name is first in display order.
            val orderedNames = buildList {
                add(name)
                visibleNames.filterTo(this) { it != name }
            }
            result += SonosGroup(
                coordinatorUuid = coordinatorUuid,
                coordinatorLocation = loc,
                coordinatorName = name,
                memberNames = orderedNames,
                memberUuids = allUuids,
            )
        }
        return result
    }

    /** Cast TXT `ca` bitmask: bit 0 = video out, bit 11 = multizone speaker group. */
    fun castDeviceType(capabilities: Int, model: String?): String {
        val isVideo = (capabilities and 0x01) != 0
        val isGroup = (capabilities and (1 shl 11)) != 0 ||
            model.orEmpty().contains("Cast Group", ignoreCase = true)
        return when {
            isGroup -> "CastAudio"
            isVideo -> "CastVideo"
            else -> "CastAudio"
        }
    }

    fun isCastGroup(capabilities: Int, model: String?): Boolean =
        (capabilities and (1 shl 11)) != 0 ||
            model.orEmpty().contains("Cast Group", ignoreCase = true)

    fun unescapeXml(text: String): String = text
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&amp;", "&")

    fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun parseDom(xml: String) = runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml.trimStart('\uFEFF').trim())))
    }.getOrNull()

    private fun firstChildElementByLocalName(parent: Element, name: String): Element? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i) as? Element ?: continue
            if (node.tagName.substringAfter(':') == name) return node
        }
        return null
    }

    private fun textOf(parent: Element, tagName: String): String? {
        val list = parent.getElementsByTagName(tagName)
        if (list.length == 0) return null
        return list.item(0)?.textContent?.trim()
    }
}
