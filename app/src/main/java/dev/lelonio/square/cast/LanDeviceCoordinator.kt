package dev.lelonio.square.cast

import android.util.Log
import dev.lelonio.square.data.DeviceDto
import dev.lelonio.square.data.RemoteConnect
import dev.lelonio.square.data.RemoteDevice
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

sealed class LanActivationResult {
    data class SpotifyConnectReady(val spotifyDeviceId: String) : LanActivationResult()
    data class Error(val message: String) : LanActivationResult()
}

/**
 * Coordinates waking LAN-discovered Google Cast, Sonos, and ZeroConf speakers
 * into the Spotify Connect cluster and remembers LAN-id -> Spotify-id aliases
 * so activated speakers never remain duplicated in the picker.
 */
object LanDeviceCoordinator {
    private const val TAG = "LanDeviceCoordinator"

    private val resolvedSpotifyIds = ConcurrentHashMap<String, String>()

    fun recordAlias(lanId: String, spotifyDeviceId: String) {
        if (lanId.isNotBlank() && spotifyDeviceId.isNotBlank()) {
            resolvedSpotifyIds[lanId] = spotifyDeviceId
        }
    }

    fun resolvedSpotifyId(lanId: String): String? = resolvedSpotifyIds[lanId]

    suspend fun activateForSpotify(
        device: LanDevice,
        cluster: List<RemoteDevice>,
        webDevices: List<DeviceDto>,
    ): LanActivationResult = withContext(Dispatchers.IO) {
        findExistingConnectId(device, cluster, webDevices)?.let { existingId ->
            recordAlias(device.id, existingId)
            return@withContext LanActivationResult.SpotifyConnectReady(existingId)
        }

        val token = NativeBridge.accessToken()?.takeIf { it.isNotBlank() }
        val username = runCatching { NativeBridge.username() }.getOrDefault("")

        when (device.kind) {
            LanKind.CAST -> {
                if (token == null) {
                    return@withContext LanActivationResult.Error("Spotify session token unavailable for Cast sign-in.")
                }
                val castSpotifyId = runCatching {
                    CastV2Client.activateSpotifyReceiver(device, token)
                }.onFailure { Log.w(TAG, "Cast activation failed for ${device.name}: $it") }.getOrNull()

                if (castSpotifyId.isNullOrBlank()) {
                    return@withContext LanActivationResult.Error("Could not launch Spotify on ${device.name}.")
                }
                recordAlias(device.id, castSpotifyId)
                awaitClusterDevice(castSpotifyId, device.name)
                LanActivationResult.SpotifyConnectReady(castSpotifyId)
            }

            LanKind.SONOS, LanKind.ZEROCONF -> {
                if (device.zeroConfPath != null) {
                    val info = ZeroConfClient.getInfo(device)
                    if (info != null) {
                        recordAlias(device.id, info.deviceId)
                        if (info.activeUser.isBlank() && token != null && username.isNotBlank()) {
                            ZeroConfClient.addUserAccessToken(device, username, token)
                        }
                        awaitClusterDevice(info.deviceId, device.name)
                        return@withContext LanActivationResult.SpotifyConnectReady(info.deviceId)
                    }
                }
                LanActivationResult.Error(
                    if (device.isSonos || device.name.contains("sonosRINCON_", ignoreCase = true)) {
                        "${device.name} is not active in Spotify Connect yet. Open Sonos once or link Spotify in the Sonos app."
                    } else {
                        "Could not reach ${device.name} on the local network."
                    },
                )
            }

            LanKind.DLNA -> LanActivationResult.Error(
                "${device.name} is a DLNA/UPnP renderer and does not support native Spotify Connect handoff.",
            )
        }
    }

    internal fun findExistingConnectId(
        device: LanDevice,
        cluster: List<RemoteDevice>,
        webDevices: List<DeviceDto>,
    ): String? {
        val candidateIds = buildSet {
            device.spotifyDeviceId?.takeIf { it.isNotBlank() }?.let(::add)
            resolvedSpotifyIds[device.id]?.takeIf { it.isNotBlank() }?.let(::add)
            if (device.isCast) add(CastV2Client.md5Hex(device.name))
        }
        cluster.firstOrNull { it.id in candidateIds }?.let { return it.id }
        webDevices.firstOrNull { dto -> dto.id != null && dto.id in candidateIds }?.id?.let { return it }

        val targetNames = buildSet {
            add(normalizeName(device.name))
            if (!device.isGroup) {
                device.memberNames.forEach { add(normalizeName(it)) }
            }
        }
        cluster.firstOrNull { normalizeName(it.name) in targetNames }?.let { return it.id }
        webDevices.firstOrNull { dto ->
            !dto.id.isNullOrBlank() && normalizeName(dto.name) in targetNames
        }?.id?.let { return it }
        return null
    }

    internal fun normalizeName(name: String): String =
        name.trim().lowercase().replace(Regex("""\s+"""), " ")

    private suspend fun awaitClusterDevice(targetId: String, name: String) {
        repeat(10) {
            runCatching { RemoteConnect.refresh() }
            if (RemoteConnect.devices.value.any { it.id == targetId || normalizeName(it.name) == normalizeName(name) }) {
                return
            }
            delay(400)
        }
    }
}
