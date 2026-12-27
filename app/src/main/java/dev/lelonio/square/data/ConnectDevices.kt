package dev.lelonio.square.data

import dev.lelonio.square.cast.LanDevice
import dev.lelonio.square.cast.LanDeviceCoordinator

internal data class ConnectDevice(
    val id: String,
    val name: String,
    val type: String,
    val isActive: Boolean,
    val source: Source,
    val canControlViaWebApi: Boolean,
    val subtitle: String? = null,
    val lanDevice: LanDevice? = null,
) {
    enum class Source { CLUSTER, WEB_API, RESTRICTED, LAN }
}

internal fun connectDevices(
    cluster: List<RemoteDevice>,
    web: List<DeviceDto>,
    hiddenId: String?,
    lan: List<LanDevice> = emptyList(),
): List<ConnectDevice> {
    val available = web.mapNotNull { device ->
        val id = device.id?.takeIf { it.isNotBlank() && it != hiddenId } ?: return@mapNotNull null
        id to device
    }.toMap()
    val clusterIds = cluster.mapTo(mutableSetOf()) { it.id }
    val cloudActive = available.entries.firstOrNull { (id, device) -> device.isActive && id !in clusterIds }?.key
    val base = cluster.filter { it.id.isNotBlank() && it.id != hiddenId }.map {
        ConnectDevice(
            id = it.id,
            name = it.name,
            type = it.type,
            isActive = it.active && cloudActive == null,
            source = ConnectDevice.Source.CLUSTER,
            canControlViaWebApi = !it.isThisPhone && available[it.id]?.isRestricted == false,
        )
    } + available.filterKeys { it !in clusterIds }.map { (id, device) ->
        val source = if (device.isRestricted) ConnectDevice.Source.RESTRICTED else ConnectDevice.Source.WEB_API
        ConnectDevice(id, device.name, device.type, device.isActive, source, !device.isRestricted)
    }

    if (lan.isEmpty()) return base

    val knownIds = base.mapTo(mutableSetOf()) { it.id }
    val knownNames = base.mapTo(mutableSetOf()) { LanDeviceCoordinator.normalizeName(it.name) }
    val lanEntries = lan.filter { dev ->
        val norm = LanDeviceCoordinator.normalizeName(dev.name)
        val aliasedId = dev.spotifyDeviceId ?: LanDeviceCoordinator.resolvedSpotifyId(dev.id)
        norm !in knownNames && (aliasedId == null || aliasedId !in knownIds)
    }.map { dev ->
        ConnectDevice(
            id = dev.id,
            name = dev.name,
            type = dev.deviceType,
            isActive = false,
            source = ConnectDevice.Source.LAN,
            canControlViaWebApi = false,
            subtitle = dev.subtitle,
            lanDevice = dev,
        )
    }
    return base + lanEntries
}

enum class ConnectControl {
    PLAY, PAUSE, NEXT, PREVIOUS;

    internal suspend fun send(api: SpotifyApi, deviceId: String) = when (this) {
        PLAY -> api.play(deviceId)
        PAUSE -> api.pause(deviceId)
        NEXT -> api.next(deviceId)
        PREVIOUS -> api.previous(deviceId)
    }
}
