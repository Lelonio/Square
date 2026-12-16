package dev.lelonio.square.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class ConnectDevicesTest {
    @Test
    fun webOnlyCarAppearsDespitePopulatedClusterAndReceivesAddressedCommands() = runBlocking {
        val requests = mutableListOf<Request>()
        val json = "application/json".toMediaType()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val isDiscovery = request.url.encodedPath == "/v1/me/player/devices"
            val body = if (isDiscovery) {
                """{"devices":[{"id":"car","name":"BYD","type":"Automobile","is_active":true}]}"""
            } else ""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(if (isDiscovery) 200 else 204).message("OK")
                .body(body.toResponseBody(json)).build()
        }.build()
        val api = Retrofit.Builder().baseUrl("https://api.spotify.com/").client(client)
            .addConverterFactory(Json.asConverterFactory(json)).build().create(SpotifyApi::class.java)
        val devices = connectDevices(listOf(phone, speaker), api.devices().devices, hiddenId = null)
        val car = devices.single { it.id == "car" }
        assertEquals(ConnectDevice.Source.WEB_API, car.source)
        assertTrue(car.canControlViaWebApi)
        assertEquals("car", devices.single { it.isActive }.id)
        assertTrue(devices.any { it.id == speaker.id })

        api.transferPlayback(TransferRequestDto(listOf(car.id)))
        ConnectControl.entries.forEach { it.send(api, car.id) }

        assertEquals(
            listOf("GET devices", "PUT player", "PUT play", "PUT pause", "POST next", "POST previous"),
            requests.map { "${it.method} ${it.url.pathSegments.last()}" },
        )
        assertEquals(listOf("car", "car", "car", "car"), requests.drop(2).map { it.url.queryParameter("device_id") })
        val payload = Buffer().also { requests[1].body!!.writeTo(it) }.readUtf8()
        assertEquals(Json.parseToJsonElement("""{"device_ids":["car"],"play":true}"""), Json.parseToJsonElement(payload))
    }

    @Test
    fun webListHonorsRestrictionsAndKeepsClusterIdentity() {
        val devices = connectDevices(
            listOf(phone, speaker),
            listOf(
                DeviceDto(id = "phone", name = "Phone"),
                DeviceDto(id = "speaker", name = "Different speaker name", isRestricted = true),
                DeviceDto(id = "car", name = "BYD", isRestricted = true),
                DeviceDto(id = null, name = "Missing ID"),
                DeviceDto(id = "", name = "Blank ID"),
            ),
            hiddenId = "phone",
        )
        assertEquals(listOf("speaker", "car"), devices.map { it.id })
        assertEquals("Speaker", devices.first().name)
        assertEquals(ConnectDevice.Source.CLUSTER, devices.first().source)
        assertEquals(ConnectDevice.Source.RESTRICTED, devices.last().source)
        assertFalse(devices.any { it.canControlViaWebApi })
    }

    private val phone = RemoteDevice("phone", "Square", "Smartphone", 0, active = true, isThisPhone = true)
    private val speaker = RemoteDevice("speaker", "Speaker", "Speaker", 0, active = false, isThisPhone = false)
}
