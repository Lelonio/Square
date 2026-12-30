package dev.lelonio.square.cast

import android.util.Log
import dev.lelonio.square.nativecore.NativeBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

data class CastMediaMetadata(
    val title: String,
    val artist: String,
    val album: String = "",
    val artworkUrl: String? = null,
    val durationMs: Long = 0L,
    val mimeType: String = "audio/mpeg",
)

data class CastSessionInfo(
    val transportId: String,
    val sessionId: String,
    val mediaSessionId: Long? = null,
)

internal data class CastWireMessage(
    val protocolVersion: Int = 0,
    val sourceId: String,
    val destinationId: String,
    val namespace: String,
    val payloadUtf8: String,
)

/** Minimal CastV2 protobuf wire codec (CastMessage schema). */
internal object CastProtobuf {
    fun encode(msg: CastWireMessage): ByteArray {
        val out = ByteArrayOutputStream()
        writeVarintField(out, 1, msg.protocolVersion.toLong())
        writeStringField(out, 2, msg.sourceId)
        writeStringField(out, 3, msg.destinationId)
        writeStringField(out, 4, msg.namespace)
        writeVarintField(out, 5, 0L) // PayloadType.STRING = 0
        writeStringField(out, 6, msg.payloadUtf8)
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): CastWireMessage? {
        var idx = 0
        var version = 0
        var sourceId = ""
        var destinationId = ""
        var namespace = ""
        var payloadUtf8 = ""

        while (idx < bytes.size) {
            val (tag, nextIdx) = readVarint(bytes, idx) ?: return null
            idx = nextIdx
            val fieldNumber = (tag ushr 3).toInt()
            val wireType = (tag and 0x07).toInt()
            when (wireType) {
                0 -> {
                    val (v, after) = readVarint(bytes, idx) ?: return null
                    idx = after
                    if (fieldNumber == 1) version = v.toInt()
                }
                2 -> {
                    val (lenLong, afterLen) = readVarint(bytes, idx) ?: return null
                    val len = lenLong.toInt()
                    if (len < 0 || afterLen + len > bytes.size) return null
                    val str = String(bytes, afterLen, len, Charsets.UTF_8)
                    idx = afterLen + len
                    when (fieldNumber) {
                        2 -> sourceId = str
                        3 -> destinationId = str
                        4 -> namespace = str
                        6 -> payloadUtf8 = str
                    }
                }
                else -> return null
            }
        }
        if (namespace.isEmpty()) return null
        return CastWireMessage(version, sourceId, destinationId, namespace, payloadUtf8)
    }

    private fun writeVarintField(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeVarint(out, ((field shl 3) or 0).toLong())
        writeVarint(out, value)
    }

    private fun writeStringField(out: ByteArrayOutputStream, field: Int, value: String) {
        val data = value.toByteArray(Charsets.UTF_8)
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, data.size.toLong())
        out.write(data)
    }

    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while ((v and 0x7FL.inv()) != 0L) {
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7FL).toInt())
    }

    private fun readVarint(bytes: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var idx = start
        while (idx < bytes.size && shift < 64) {
            val b = bytes[idx++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to idx
            shift += 7
        }
        return null
    }
}

/**
 * Lightweight CastV2 client over TLS (port 8009) supporting Spotify's Cast receiver
 * (CC32E753) via /device-auth/v1/refresh and the Default Media Receiver (CC1AD845).
 */
object CastV2Client {
    private const val TAG = "CastV2Client"
    private const val SENDER_ID = "sender-0"
    private const val RECEIVER_ID = "receiver-0"

    private const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    private const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    private const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
    private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"
    private const val NS_SPOTIFY = "urn:x-cast:com.spotify.chromecast.secure.v1"

    const val SPOTIFY_APP_ID = "CC32E753"
    const val DEFAULT_MEDIA_APP_ID = "CC1AD845"

    private val reqCounter = AtomicInteger(1)
    private val authHttp = OkHttpClient.Builder()
        .connectTimeout(6000, TimeUnit.MILLISECONDS)
        .readTimeout(12000, TimeUnit.MILLISECONDS)
        .writeTimeout(6000, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var activeSpotifyConn: CastConnection? = null

    private val trustAllSsl: SSLContext by lazy {
        val tm = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        SSLContext.getInstance("TLS").apply { init(null, tm, SecureRandom()) }
    }

    /** Spotify apps identify Cast targets by lowercase MD5 hex of the Cast friendly name. */
    internal fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            digest.forEach { b -> append("%02x".format(b.toInt() and 0xFF)) }
        }
    }

    /**
     * Launches Spotify's Cast receiver on [device], runs `getInfo` (with MD5 `deviceID`),
     * mints a per-device token via `/device-auth/v1/refresh`, sends `addUser`, and keeps
     * the CastV2 TLS socket open with heartbeats while Connect transfer completes.
     */
    suspend fun activateSpotifyReceiver(
        device: LanDevice,
        accessToken: String,
    ): String? = withContext(Dispatchers.IO) {
        activeSpotifyConn?.close()
        activeSpotifyConn = null

        val conn = openSocket(device)
        var keepOpen = false
        try {
            conn.connect(RECEIVER_ID)
            val session = conn.launchApp(SPOTIFY_APP_ID) ?: run {
                Log.w(TAG, "launchApp($SPOTIFY_APP_ID) returned null on ${device.name}")
                return@withContext null
            }
            conn.connect(session.transportId)

            val requestedDeviceId = md5Hex(device.name)
            val getInfoReq = JSONObject()
                .put("type", "getInfo")
                .put(
                    "payload",
                    JSONObject()
                        .put("remoteName", device.name)
                        .put("deviceID", requestedDeviceId)
                        .put("deviceAPI_isGroup", device.isGroup),
                )
            Log.i(TAG, "-> getInfo (${device.name}): $getInfoReq")
            conn.send(session.transportId, NS_SPOTIFY, getInfoReq.toString())

            val infoResp = conn.readUntil(timeoutMs = 8_000L) { msg ->
                msg.namespace == NS_SPOTIFY &&
                    runCatching { JSONObject(msg.payloadUtf8).optString("type") }.getOrNull() in
                    setOf("getInfoResponse", "getInfoError")
            } ?: run {
                Log.w(TAG, "Timed out waiting for getInfoResponse on ${device.name}")
                return@withContext null
            }
            Log.i(TAG, "<- getInfo (${device.name}): ${infoResp.payloadUtf8}")

            val infoRoot = runCatching { JSONObject(infoResp.payloadUtf8) }.getOrNull() ?: return@withContext null
            val infoType = infoRoot.optString("type")
            val infoPayload = infoRoot.optJSONObject("payload")
            if (infoType != "getInfoResponse" || infoPayload == null || infoPayload.optInt("status", 101) != 101) {
                Log.w(TAG, "Cast getInfo failed on ${device.name}: ${infoResp.payloadUtf8}")
                return@withContext null
            }

            val clientId = infoPayload.optString("clientID").ifBlank { infoPayload.optString("clientId") }
            val respDeviceId = infoPayload.optString("deviceID")
                .ifBlank { infoPayload.optString("deviceId") }
                .ifBlank { requestedDeviceId }

            if (clientId.isBlank()) {
                Log.w(TAG, "Cast getInfoResponse missing clientID on ${device.name}")
                return@withContext null
            }

            val castToken = mintCastAccessToken(clientId, respDeviceId, accessToken) ?: run {
                Log.w(TAG, "Failed to mint Cast device-auth token for clientId=$clientId deviceId=$respDeviceId")
                return@withContext null
            }

            val addUserReq = JSONObject()
                .put("type", "addUser")
                .put(
                    "payload",
                    JSONObject()
                        .put("blob", castToken)
                        .put("tokenType", "accesstoken"),
                )
            Log.i(TAG, "-> addUser (${device.name}) for clientId=$clientId deviceId=$respDeviceId")
            conn.send(session.transportId, NS_SPOTIFY, addUserReq.toString())

            val addUserResp = conn.readUntil(timeoutMs = 10_000L) { msg ->
                msg.namespace == NS_SPOTIFY &&
                    runCatching { JSONObject(msg.payloadUtf8).optString("type") }.getOrNull() in
                    setOf("addUserResponse", "addUserError")
            } ?: run {
                Log.w(TAG, "Timed out waiting for addUserResponse on ${device.name}")
                return@withContext null
            }
            Log.i(TAG, "<- addUser (${device.name}): ${addUserResp.payloadUtf8}")

            val addRoot = runCatching { JSONObject(addUserResp.payloadUtf8) }.getOrNull() ?: return@withContext null
            val addPayload = addRoot.optJSONObject("payload")
            if (addRoot.optString("type") != "addUserResponse" || addPayload?.optInt("status", -1) != 101) {
                Log.w(TAG, "Spotify Cast addUser rejected on ${device.name}: ${addUserResp.payloadUtf8}")
                return@withContext null
            }

            val finalDeviceId = addPayload.optString("deviceId")
                .ifBlank { addPayload.optString("deviceID") }
                .ifBlank { respDeviceId }

            activeSpotifyConn = conn
            keepOpen = true
            startKeepAlive(conn, device.name)
            finalDeviceId
        } finally {
            if (!keepOpen) conn.close()
        }
    }

    private fun startKeepAlive(conn: CastConnection, name: String) {
        Thread({
            try {
                // Keep CastV2 alive with PING/PONG while Connect transfers and starts playback.
                conn.readUntil(timeoutMs = 30_000L) { msg ->
                    if (msg.namespace == NS_SPOTIFY) {
                        Log.i(TAG, "<- spotify event ($name): ${msg.payloadUtf8}")
                    }
                    false
                }
            } finally {
                if (activeSpotifyConn === conn) activeSpotifyConn = null
                conn.close()
            }
        }, "SquareCastKeepAlive").apply {
            isDaemon = true
            start()
        }
    }

    private fun mintCastAccessToken(clientId: String, deviceId: String, fallbackToken: String): String? {
        val payload = JSONObject()
            .put("clientId", clientId)
            .put("deviceId", deviceId)
            .toString()
        val payloadBytes = payload.toByteArray(Charsets.UTF_8)

        // 1. Try Square's spclient (regional endpoint + client-token + login5 Bearer auth).
        val spclientBody = runCatching {
            val bytes = NativeBridge.spclientBytes(
                method = "POST",
                path = "/device-auth/v1/refresh",
                body = payloadBytes,
                headers = "Content-Type: text/plain;charset=UTF-8",
            )
            String(bytes, Charsets.UTF_8)
        }.onFailure {
            Log.w(TAG, "spclient device-auth failed: $it")
        }.getOrNull()

        extractAccessToken(spclientBody)?.let { return it }

        // 2. Fallback: direct POST to spclient.wg.spotify.com with login5 Bearer token.
        val req = Request.Builder()
            .url("https://spclient.wg.spotify.com/device-auth/v1/refresh")
            .header("Authorization", "Bearer $fallbackToken")
            .post(payload.toRequestBody("text/plain;charset=UTF-8".toMediaType()))
            .build()
        val directBody = runCatching {
            authHttp.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w(TAG, "direct device-auth HTTP ${resp.code}: $text")
                    return@use null
                }
                text
            }
        }.onFailure {
            Log.w(TAG, "direct device-auth error: $it")
        }.getOrNull()

        return extractAccessToken(directBody)
    }

    internal fun extractAccessToken(jsonText: String?): String? {
        if (jsonText.isNullOrBlank()) return null
        return runCatching {
            JSONObject(jsonText).optString("accessToken").takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    /**
     * Loads and starts playing a direct HTTP audio URL on [device] via Default Media Receiver.
     */
    suspend fun loadDirectMedia(
        device: LanDevice,
        streamUrl: String,
        meta: CastMediaMetadata,
        startPositionMs: Long = 0L,
    ): CastSessionInfo? = withContext(Dispatchers.IO) {
        openSocket(device).use { conn ->
            conn.connect(RECEIVER_ID)
            val session = conn.launchApp(DEFAULT_MEDIA_APP_ID) ?: return@withContext null
            conn.connect(session.transportId)

            val md = JSONObject()
                .put("metadataType", 3)
                .put("title", meta.title)
                .put("artist", meta.artist)
                .put("albumName", meta.album)
            if (!meta.artworkUrl.isNullOrBlank()) {
                md.put("images", JSONArray().put(JSONObject().put("url", meta.artworkUrl)))
            }
            val media = JSONObject()
                .put("contentId", streamUrl)
                .put("streamType", "BUFFERED")
                .put("contentType", meta.mimeType)
                .put("metadata", md)
            if (meta.durationMs > 0L) {
                media.put("duration", meta.durationMs / 1000.0)
            }

            val reqId = reqCounter.getAndIncrement()
            val load = JSONObject()
                .put("type", "LOAD")
                .put("requestId", reqId)
                .put("autoplay", true)
                .put("currentTime", startPositionMs / 1000.0)
                .put("media", media)
            conn.send(session.transportId, NS_MEDIA, load.toString())

            val statusMsg = conn.readUntil(timeoutMs = 8_000L) { msg ->
                msg.namespace == NS_MEDIA &&
                    runCatching { JSONObject(msg.payloadUtf8).optString("type") }.getOrNull() == "MEDIA_STATUS"
            }
            val mediaSessionId = statusMsg?.let { msg ->
                runCatching {
                    JSONObject(msg.payloadUtf8)
                        .optJSONArray("status")
                        ?.optJSONObject(0)
                        ?.optLong("mediaSessionId")
                }.getOrNull()
            }
            session.copy(mediaSessionId = mediaSessionId)
        }
    }

    suspend fun sendMediaCommand(
        device: LanDevice,
        session: CastSessionInfo,
        type: String,
        currentTimeSec: Double? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            openSocket(device).use { conn ->
                conn.connect(RECEIVER_ID)
                conn.connect(session.transportId)
                val body = JSONObject()
                    .put("type", type)
                    .put("requestId", reqCounter.getAndIncrement())
                session.mediaSessionId?.let { body.put("mediaSessionId", it) }
                if (currentTimeSec != null) body.put("currentTime", currentTimeSec)
                conn.send(session.transportId, NS_MEDIA, body.toString())
                true
            }
        }.getOrDefault(false)
    }

    suspend fun setVolume(device: LanDevice, level01: Float): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            openSocket(device).use { conn ->
                conn.connect(RECEIVER_ID)
                val body = JSONObject()
                    .put("type", "SET_VOLUME")
                    .put("requestId", reqCounter.getAndIncrement())
                    .put("volume", JSONObject().put("level", level01.coerceIn(0f, 1f).toDouble()))
                conn.send(RECEIVER_ID, NS_RECEIVER, body.toString())
                true
            }
        }.getOrDefault(false)
    }

    suspend fun stopReceiver(device: LanDevice, sessionId: String? = null): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            openSocket(device).use { conn ->
                conn.connect(RECEIVER_ID)
                val body = JSONObject()
                    .put("type", "STOP")
                    .put("requestId", reqCounter.getAndIncrement())
                if (!sessionId.isNullOrBlank()) body.put("sessionId", sessionId)
                conn.send(RECEIVER_ID, NS_RECEIVER, body.toString())
                true
            }
        }.getOrDefault(false)
    }

    private fun openSocket(device: LanDevice): CastConnection {
        val sock = trustAllSsl.socketFactory.createSocket() as SSLSocket
        sock.connect(InetSocketAddress(device.host, device.port), 4_000)
        sock.soTimeout = 4_000
        sock.startHandshake()
        return CastConnection(sock)
    }

    private class CastConnection(private val socket: SSLSocket) : AutoCloseable {
        private val input = DataInputStream(socket.inputStream)
        private val output = DataOutputStream(socket.outputStream)
        private val writeLock = Any()

        fun connect(destinationId: String) {
            send(destinationId, NS_CONNECTION, """{"type":"CONNECT"}""")
        }

        fun send(destinationId: String, namespace: String, json: String) {
            val encoded = CastProtobuf.encode(
                CastWireMessage(
                    sourceId = SENDER_ID,
                    destinationId = destinationId,
                    namespace = namespace,
                    payloadUtf8 = json,
                ),
            )
            synchronized(writeLock) {
                output.writeInt(encoded.size)
                output.write(encoded)
                output.flush()
            }
        }

        fun launchApp(appId: String): CastSessionInfo? {
            val reqId = reqCounter.getAndIncrement()
            val launch = JSONObject()
                .put("type", "LAUNCH")
                .put("requestId", reqId)
                .put("appId", appId)
            send(RECEIVER_ID, NS_RECEIVER, launch.toString())

            val status = readUntil(timeoutMs = 10_000L) { msg ->
                if (msg.namespace != NS_RECEIVER) return@readUntil false
                val obj = runCatching { JSONObject(msg.payloadUtf8) }.getOrNull() ?: return@readUntil false
                if (obj.optString("type") != "RECEIVER_STATUS") return@readUntil false
                val apps = obj.optJSONObject("status")?.optJSONArray("applications") ?: return@readUntil false
                (0 until apps.length()).any { apps.optJSONObject(it)?.optString("appId") == appId }
            } ?: return null

            val apps = JSONObject(status.payloadUtf8).optJSONObject("status")?.optJSONArray("applications") ?: return null
            for (i in 0 until apps.length()) {
                val app = apps.optJSONObject(i) ?: continue
                if (app.optString("appId") == appId) {
                    val transportId = app.optString("transportId")
                    val sessionId = app.optString("sessionId")
                    if (transportId.isNotBlank() && sessionId.isNotBlank()) {
                        return CastSessionInfo(transportId, sessionId)
                    }
                }
            }
            return null
        }

        fun readUntil(timeoutMs: Long, predicate: (CastWireMessage) -> Boolean): CastWireMessage? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val remaining = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(100)
                runCatching { socket.soTimeout = remaining }
                val msg = runCatching { readOne() }.getOrNull() ?: return null
                if (msg.namespace == NS_HEARTBEAT && msg.payloadUtf8.contains("PING")) {
                    runCatching { send(msg.sourceId, NS_HEARTBEAT, """{"type":"PONG"}""") }
                    continue
                }
                if (predicate(msg)) return msg
            }
            return null
        }

        private fun readOne(): CastWireMessage? {
            val len = input.readInt()
            if (len <= 0 || len > 1_048_576) return null
            val buf = ByteArray(len)
            input.readFully(buf)
            return CastProtobuf.decode(buf)
        }

        override fun close() {
            runCatching { socket.close() }
        }
    }
}
