package dev.lelonio.square.cast

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ZeroConfInfo(
    val deviceId: String,
    val remoteName: String,
    val activeUser: String,
    val publicKey: String,
    val deviceType: String,
)

/**
 * Talks to LAN Spotify Connect (ZeroConf) endpoints such as Sonos speakers and
 * Spotify-enabled receivers (`?action=getInfo` / `action=addUser`).
 */
object ZeroConfClient {
    private const val TAG = "ZeroConfClient"

    private val http = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .build()

    suspend fun getInfo(device: LanDevice): ZeroConfInfo? = withContext(Dispatchers.IO) {
        val url = endpointUrl(device) ?: return@withContext null
        val sep = if ('?' in url) '&' else '?'
        val req = Request.Builder().url("${url}${sep}action=getInfo").get().build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val json = JSONObject(resp.body?.string().orEmpty())
                val id = json.optString("deviceID").takeIf { it.isNotBlank() } ?: return@use null
                ZeroConfInfo(
                    deviceId = id,
                    remoteName = json.optString("remoteName").ifBlank { device.name },
                    activeUser = json.optString("activeUser"),
                    publicKey = json.optString("publicKey"),
                    deviceType = json.optString("deviceType").ifBlank { device.deviceType },
                )
            }
        }.onFailure { Log.w(TAG, "ZeroConf getInfo failed for ${device.name}: $it") }.getOrNull()
    }

    /**
     * Attempts a token-based `addUser` wake for speakers that accept access-token
     * ZeroConf sign-in (returns true on HTTP 200 + status 101).
     */
    suspend fun addUserAccessToken(
        device: LanDevice,
        username: String,
        accessToken: String,
    ): Boolean = withContext(Dispatchers.IO) {
        val url = endpointUrl(device) ?: return@withContext false
        val body = FormBody.Builder()
            .add("action", "addUser")
            .add("userName", username)
            .add("blob", accessToken)
            .add("tokenType", "accesstoken")
            .build()
        val req = Request.Builder().url(url).post(body).build()
        runCatching {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val text = resp.body?.string().orEmpty()
                val status = runCatching { JSONObject(text).optInt("status", -1) }.getOrDefault(-1)
                status == 101
            }
        }.onFailure { Log.w(TAG, "ZeroConf addUser failed for ${device.name}: $it") }.getOrDefault(false)
    }

    private fun endpointUrl(device: LanDevice): String? {
        val rawPath = device.zeroConfPath ?: return null
        val port = device.zeroConfPort ?: device.port
        val path = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
        return "http://${device.host}:$port$path"
    }
}
