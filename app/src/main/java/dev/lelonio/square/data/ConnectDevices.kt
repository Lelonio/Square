package dev.lelonio.square.data

internal data class ConnectDevice(
    val id: String,
    val name: String,
    val type: String,
    val isActive: Boolean,
    val source: Source,
    val canControlViaWebApi: Boolean,
) {
    enum class Source { CLUSTER, WEB_API, RESTRICTED }
}

internal fun connectDevices(
    cluster: List<RemoteDevice>,
    web: List<DeviceDto>,
    hiddenId: String?,
): List<ConnectDevice> {
    val available = web.mapNotNull { device ->
        val id = device.id?.takeIf { it.isNotBlank() && it != hiddenId } ?: return@mapNotNull null
        id to device
    }.toMap()
    val clusterIds = cluster.mapTo(mutableSetOf()) { it.id }
    // Keep cluster entries even when the Web API omits them. A cloud-only active
    // device still takes precedence over the cluster's incomplete active-device flag.
    val cloudActive = available.entries.firstOrNull { (id, device) -> device.isActive && id !in clusterIds }?.key
    return cluster.filter { it.id.isNotBlank() && it.id != hiddenId }.map {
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
