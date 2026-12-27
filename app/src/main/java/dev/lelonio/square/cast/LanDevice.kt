package dev.lelonio.square.cast

enum class LanKind { CAST, SONOS, DLNA, ZEROCONF }

data class LanDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val kind: LanKind,
    val deviceType: String,
    val subtitle: String,
    val avTransportUrl: String? = null,
    val renderingControlUrl: String? = null,
    val zoneTopologyUrl: String? = null,
    val zeroConfPath: String? = null,
    val zeroConfPort: Int? = null,
    val spotifyDeviceId: String? = null,
    val modelName: String? = null,
    val memberNames: List<String> = emptyList(),
    val castCapabilities: Int = 0,
    val isGroup: Boolean = false,
) {
    val isCast: Boolean get() = kind == LanKind.CAST
    val isSonos: Boolean get() = kind == LanKind.SONOS
    val isDlna: Boolean get() = kind == LanKind.DLNA
    val isZeroConfOnly: Boolean get() = kind == LanKind.ZEROCONF
}
