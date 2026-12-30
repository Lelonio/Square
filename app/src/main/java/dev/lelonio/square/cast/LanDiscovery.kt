package dev.lelonio.square.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Discovers Google Cast, Sonos, DLNA/UPnP, and Spotify ZeroConf devices on the LAN.
 */
object LanDiscovery {
    private const val TAG = "LanDiscovery"
    private const val CAST_SERVICE = "_googlecast._tcp."
    private const val SPOTIFY_CONNECT_SERVICE = "_spotify-connect._tcp."
    private const val SSDP_ADDR = "239.255.255.250"
    private const val SSDP_PORT = 1900

    private val nsdExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SquareNsd").apply { isDaemon = true }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3000, TimeUnit.MILLISECONDS)
        .writeTimeout(2500, TimeUnit.MILLISECONDS)
        .build()

    private val _devices = MutableStateFlow<List<LanDevice>>(emptyList())
    val devices: StateFlow<List<LanDevice>> = _devices.asStateFlow()

    suspend fun scan(context: Context, durationMs: Long = 3_200L): List<LanDevice> =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val ownSoloistName = runCatching {
                dev.lelonio.square.playback.ConnectName.forSoloist(appContext)
            }.getOrDefault("")

            val (castList, zeroConfList, ssdpUpnpList) = coroutineScope {
                val castJob = async { discoverCast(appContext, durationMs) }
                val zeroConfJob = async { discoverZeroConf(appContext, durationMs, ownSoloistName) }
                val ssdpJob = async { discoverUpnpAndSonos(appContext, durationMs) }
                Triple(castJob.await(), zeroConfJob.await(), ssdpJob.await())
            }

            // Fallback: if SSDP multicast missed a Sonos speaker advertised via mDNS ZeroConf
            // (e.g. "sonosRINCON_..."), probe port 1400 directly over unicast TCP HTTP.
            val ssdpHosts = ssdpUpnpList.mapTo(mutableSetOf()) { it.host }
            val missedSonosHosts = zeroConfList
                .filter { it.name.contains("sonosRINCON_", ignoreCase = true) && it.host !in ssdpHosts }
                .map { it.host }
                .distinct()
            val probedSonos = if (missedSonosHosts.isNotEmpty()) {
                val entries = probeSonosHosts(missedSonosHosts)
                buildSonosCoordinatorDevices(entries)
            } else {
                emptyList()
            }

            val upnpList = (ssdpUpnpList + probedSonos).distinctBy { it.id }

            // Attach matching Spotify ZeroConf CPath/port onto Sonos devices by host IP.
            val zcByHost = zeroConfList.associateBy { it.host }
            val usedZcHosts = mutableSetOf<String>()

            val enrichedUpnp = upnpList.map { dev ->
                val zc = zcByHost[dev.host]
                if (zc != null && dev.isSonos) {
                    usedZcHosts += dev.host
                    dev.copy(zeroConfPath = zc.zeroConfPath, zeroConfPort = zc.port)
                } else {
                    dev
                }
            }

            val remainingZc = zeroConfList.filter { it.host !in usedZcHosts }

            // Query ZeroConf getInfo concurrently to grab exact Spotify deviceID (for deduplication)
            // and replace raw "sonosRINCON_..." service names with the speaker's friendly name.
            val withIds = coroutineScope {
                (enrichedUpnp + remainingZc).map { dev ->
                    async {
                        if (dev.zeroConfPath == null) return@async dev
                        val info = ZeroConfClient.getInfo(dev) ?: return@async dev
                        LanDeviceCoordinator.recordAlias(dev.id, info.deviceId)
                        val cleanName = if (
                            dev.name.contains("sonosRINCON_", ignoreCase = true) &&
                            info.remoteName.isNotBlank() &&
                            !info.remoteName.contains("sonosRINCON_", ignoreCase = true)
                        ) {
                            info.remoteName
                        } else {
                            dev.name
                        }
                        dev.copy(name = cleanName, spotifyDeviceId = info.deviceId)
                    }
                }.map { it.await() }
            }

            val merged = (castList + withIds)
                .filterNot { it.isZeroConfOnly && it.name.equals("Spotify Desktop Launcher", ignoreCase = true) }
                .distinctBy { it.id }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

            _devices.value = merged
            Log.i(
                TAG,
                "scan complete: ${castList.size} cast, ${withIds.count { it.isSonos }} sonos, " +
                    "${withIds.count { it.isDlna }} dlna, ${withIds.count { it.isZeroConfOnly }} zeroconf",
            )
            merged.forEach { dev ->
                Log.i(
                    TAG,
                    "  [${dev.kind}] ${dev.name} (${dev.host}:${dev.port}) model=${dev.modelName} " +
                        "zc=${dev.zeroConfPath} spotifyId=${dev.spotifyDeviceId}",
                )
            }
            merged
        }

    private suspend fun probeSonosHosts(hosts: List<String>): List<Pair<String, UpnpDescription>> =
        coroutineScope {
            hosts.map { host ->
                async {
                    val url = "http://$host:1400/xml/device_description.xml"
                    val xml = fetchText(url) ?: return@async null
                    val desc = LanXml.parseUpnpDescription(xml, url) ?: return@async null
                    Log.i(TAG, "Direct Sonos probe OK: $host -> room=${desc.roomName} model=${desc.modelName}")
                    url to desc
                }
            }.mapNotNull { it.await() }
        }

    private suspend fun discoverCast(context: Context, durationMs: Long): List<LanDevice> {
        val resolved = discoverNsdServices(context, CAST_SERVICE, durationMs)
        return resolved.mapNotNull { info ->
            val host = hostIpv4(info) ?: return@mapNotNull null
            val port = info.port.takeIf { it > 0 } ?: 8009
            val attrs = txtMap(info)
            val fn = attrs["fn"]?.takeIf { it.isNotBlank() } ?: info.serviceName
            val rawId = attrs["id"]?.takeIf { it.isNotBlank() } ?: "$host:$port"
            val model = attrs["md"]?.takeIf { it.isNotBlank() }
            val ca = attrs["ca"]?.toIntOrNull() ?: 0
            val group = LanXml.isCastGroup(ca, model)
            LanDevice(
                id = "cast:$rawId",
                name = fn,
                host = host,
                port = port,
                kind = LanKind.CAST,
                deviceType = LanXml.castDeviceType(ca, model),
                subtitle = if (group) "Google Cast Group" else "Google Cast",
                spotifyDeviceId = CastV2Client.md5Hex(fn),
                modelName = model,
                castCapabilities = ca,
                isGroup = group,
            )
        }
    }

    private suspend fun discoverZeroConf(
        context: Context,
        durationMs: Long,
        ownSoloistName: String,
    ): List<LanDevice> {
        val resolved = discoverNsdServices(context, SPOTIFY_CONNECT_SERVICE, durationMs)
        return resolved.mapNotNull { info ->
            if (ownSoloistName.isNotBlank() && info.serviceName.equals(ownSoloistName, ignoreCase = true)) {
                return@mapNotNull null
            }
            if (info.serviceName.equals("Spotify Desktop Launcher", ignoreCase = true)) {
                return@mapNotNull null
            }
            val host = hostIpv4(info) ?: return@mapNotNull null
            val port = info.port.takeIf { it > 0 } ?: return@mapNotNull null
            val attrs = txtMap(info)
            val cpath = attrs["CPath"] ?: attrs["cpath"] ?: "/"
            val looksSonos = info.serviceName.contains("sonosRINCON_", ignoreCase = true)
            LanDevice(
                id = "zeroconf:$host:$port",
                name = info.serviceName,
                host = host,
                port = port,
                kind = LanKind.ZEROCONF,
                deviceType = "Speaker",
                subtitle = if (looksSonos) "Sonos" else "Spotify Connect (LAN)",
                zeroConfPath = cpath,
                zeroConfPort = port,
            )
        }
    }

    private suspend fun discoverNsdServices(
        context: Context,
        serviceType: String,
        durationMs: Long,
    ): List<NsdServiceInfo> {
        val nsd = context.getSystemService(NsdManager::class.java) ?: return emptyList()
        val found = ConcurrentHashMap<String, NsdServiceInfo>()
        val lock = Any()
        var active = true
        val callbacks = mutableListOf<NsdManager.ServiceInfoCallback>()

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "NSD start failed ($serviceType): $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val cb = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                        override fun onServiceUpdated(info: NsdServiceInfo) {
                            if (synchronized(lock) { active }) {
                                found[info.serviceName] = info
                            }
                        }
                        override fun onServiceLost() = Unit
                        override fun onServiceInfoCallbackUnregistered() = Unit
                    }
                    synchronized(lock) {
                        if (!active) return
                        runCatching {
                            nsd.registerServiceInfoCallback(serviceInfo, nsdExecutor, cb)
                        }.onSuccess {
                            callbacks += cb
                        }.onFailure {
                            Log.w(TAG, "NSD callback registration failed ($serviceType): $it")
                        }
                    }
                } else {
                    if (!synchronized(lock) { active }) return
                    @Suppress("DEPRECATION")
                    runCatching {
                        nsd.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = Unit
                                override fun onServiceResolved(info: NsdServiceInfo) {
                                    if (synchronized(lock) { active }) {
                                        found[info.serviceName] = info
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }

        val started = runCatching {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        }.onFailure { Log.w(TAG, "NSD discover failed ($serviceType): $it") }.isSuccess

        try {
            if (started) delay(durationMs)
        } finally {
            val toUnregister = synchronized(lock) {
                active = false
                callbacks.toList().also { callbacks.clear() }
            }
            if (started) runCatching { nsd.stopServiceDiscovery(discoveryListener) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                toUnregister.forEach { cb -> runCatching { nsd.unregisterServiceInfoCallback(cb) } }
            }
        }
        return found.values.toList()
    }

    private suspend fun discoverUpnpAndSonos(context: Context, durationMs: Long): List<LanDevice> {
        val wifi = context.getSystemService(WifiManager::class.java)
        val lock = runCatching {
            wifi?.createMulticastLock("SquareSsdp")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()

        val locations = mutableSetOf<String>()
        val targets = listOf(
            "urn:schemas-upnp-org:device:ZonePlayer:1",
            "urn:schemas-upnp-org:device:MediaRenderer:1",
        )
        try {
            val socket = DatagramSocket().apply {
                soTimeout = 350
                reuseAddress = true
            }
            socket.use { sock ->
                val group = InetAddress.getByName(SSDP_ADDR)
                fun sendBurst() {
                    for (st in targets) {
                        val msg = buildString {
                            append("M-SEARCH * HTTP/1.1\r\n")
                            append("HOST: $SSDP_ADDR:$SSDP_PORT\r\n")
                            append("MAN: \"ssdp:discover\"\r\n")
                            append("MX: 2\r\n")
                            append("ST: $st\r\n")
                            append("\r\n")
                        }.toByteArray(Charsets.UTF_8)
                        runCatching { sock.send(DatagramPacket(msg, msg.size, group, SSDP_PORT)) }
                    }
                }

                val start = System.currentTimeMillis()
                val secondBurstAt = start + 500L
                val deadline = start + durationMs.coerceAtMost(2_800L)
                var sentSecond = false
                sendBurst()

                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    if (!sentSecond && System.currentTimeMillis() >= secondBurstAt) {
                        sentSecond = true
                        sendBurst()
                    }
                    val reply = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(reply)
                        val text = String(reply.data, 0, reply.length, Charsets.UTF_8)
                        LanXml.parseSsdpLocation(text)?.let { locations += it }
                    } catch (_: SocketTimeoutException) {
                        // Keep waiting until deadline.
                    } catch (_: Exception) {
                        break
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SSDP scan failed: $e")
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }

        if (locations.isEmpty()) return emptyList()
        Log.i(TAG, "SSDP locations (${locations.size}): ${locations.joinToString()}")

        val descriptions = coroutineScope {
            locations.map { loc ->
                async {
                    val xml = fetchText(loc) ?: return@async null
                    val desc = LanXml.parseUpnpDescription(xml, loc) ?: return@async null
                    loc to desc
                }
            }.mapNotNull { it.await() }
        }

        val sonosEntries = descriptions.filter { it.second.isSonos }
        val dlnaEntries = descriptions.filter { !it.second.isSonos && it.second.avTransportUrl != null }

        val sonosDevices = buildSonosCoordinatorDevices(sonosEntries)
        val dlnaDevices = dlnaEntries.mapNotNull { (loc, desc) ->
            val uri = runCatching { URI(loc) }.getOrNull() ?: return@mapNotNull null
            val host = uri.host ?: return@mapNotNull null
            val port = if (uri.port > 0) uri.port else 80
            val idKey = desc.udn.ifBlank { "$host:$port" }
            LanDevice(
                id = "dlna:$idKey",
                name = desc.friendlyName,
                host = host,
                port = port,
                kind = LanKind.DLNA,
                deviceType = "Speaker",
                subtitle = "DLNA / UPnP",
                avTransportUrl = desc.avTransportUrl,
                renderingControlUrl = desc.renderingControlUrl,
                modelName = desc.modelName.takeIf { it.isNotBlank() },
            )
        }

        return sonosDevices + dlnaDevices
    }

    private fun buildSonosCoordinatorDevices(
        sonosEntries: List<Pair<String, UpnpDescription>>,
    ): List<LanDevice> {
        if (sonosEntries.isEmpty()) return emptyList()

        val byLocation = sonosEntries.associateBy { it.first }
        val byUuid = sonosEntries.associateBy { it.second.udn }

        val topologyUrl = sonosEntries.firstNotNullOfOrNull { it.second.zoneTopologyUrl }
        val groups = topologyUrl?.let(::fetchSonosTopology).orEmpty()

        if (groups.isNotEmpty()) {
            return groups.mapNotNull { group ->
                val uri = runCatching { URI(group.coordinatorLocation) }.getOrNull() ?: return@mapNotNull null
                val host = uri.host ?: return@mapNotNull null
                val port = if (uri.port > 0) uri.port else 1400
                val desc = byUuid[group.coordinatorUuid]?.second
                    ?: byLocation[group.coordinatorLocation]?.second
                val base = "http://$host:$port"
                val avUrl = desc?.avTransportUrl ?: "$base/MediaRenderer/AVTransport/Control"
                val rcUrl = desc?.renderingControlUrl ?: "$base/MediaRenderer/RenderingControl/Control"
                val ztUrl = desc?.zoneTopologyUrl ?: "$base/ZoneGroupTopology/Control"
                LanDevice(
                    id = "sonos:${group.coordinatorUuid}",
                    name = group.displayName,
                    host = host,
                    port = port,
                    kind = LanKind.SONOS,
                    deviceType = "Speaker",
                    subtitle = if (group.memberNames.size > 1) {
                        "Sonos Group (${group.memberNames.size} rooms)"
                    } else {
                        "Sonos"
                    },
                    avTransportUrl = avUrl,
                    renderingControlUrl = rcUrl,
                    zoneTopologyUrl = ztUrl,
                    modelName = desc?.modelName?.takeIf { it.isNotBlank() },
                    memberNames = group.memberNames,
                    isGroup = group.memberNames.size > 1,
                )
            }
        }

        return sonosEntries.mapNotNull { (loc, desc) ->
            val uri = runCatching { URI(loc) }.getOrNull() ?: return@mapNotNull null
            val host = uri.host ?: return@mapNotNull null
            val port = if (uri.port > 0) uri.port else 1400
            val idKey = desc.udn.ifBlank { "$host:$port" }
            LanDevice(
                id = "sonos:$idKey",
                name = desc.roomName ?: desc.friendlyName,
                host = host,
                port = port,
                kind = LanKind.SONOS,
                deviceType = "Speaker",
                subtitle = "Sonos",
                avTransportUrl = desc.avTransportUrl,
                renderingControlUrl = desc.renderingControlUrl,
                zoneTopologyUrl = desc.zoneTopologyUrl,
                modelName = desc.modelName.takeIf { it.isNotBlank() },
            )
        }
    }

    private fun fetchSonosTopology(controlUrl: String): List<SonosGroup> {
        val body = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>
                <u:GetZoneGroupState xmlns:u="urn:schemas-upnp-org:service:ZoneGroupTopology:1"/>
              </s:Body>
            </s:Envelope>
        """.trimIndent()
        val req = Request.Builder()
            .url(controlUrl)
            .header("SOAPACTION", "\"urn:schemas-upnp-org:service:ZoneGroupTopology:1#GetZoneGroupState\"")
            .post(body.toRequestBody("text/xml; charset=\"utf-8\"".toMediaType()))
            .build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "Sonos topology HTTP ${resp.code} on $controlUrl")
                    return emptyList()
                }
                val text = resp.body?.string().orEmpty()
                LanXml.parseZoneGroupState(text)
            }
        }.onFailure { Log.w(TAG, "Sonos topology error on $controlUrl: $it") }.getOrDefault(emptyList())
    }

    private fun fetchText(url: String): String? {
        val req = Request.Builder().url(url).get().build()
        return runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w(TAG, "HTTP ${resp.code} fetching $url")
                    return null
                }
                resp.body?.string()
            }
        }.onFailure { Log.w(TAG, "fetchText error on $url: $it") }.getOrNull()
    }

    private fun hostIpv4(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val addrs = info.hostAddresses
            addrs.firstOrNull { it is Inet4Address }?.hostAddress?.let { return it }
            addrs.firstOrNull()?.hostAddress?.let { return it }
        }
        @Suppress("DEPRECATION")
        return info.host?.hostAddress
    }

    private fun txtMap(info: NsdServiceInfo): Map<String, String> =
        info.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8).orEmpty() }
}
