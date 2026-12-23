package dev.lelonio.square.backend.youtube

import com.metrolist.innertube.SendOnce
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class SendOnceTest {
    /** How often [path] arrives where the first connection of two goes without an answer. */
    private fun arrivals(path: String): Int {
        val arrived = AtomicInteger()
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            // One request answered on it, so that the next goes over a
            // connection already in use, as on the phone.
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val socket = server.accept()
                        thread(isDaemon = true) {
                            runCatching {
                                socket.use {
                                    val input = it.getInputStream().bufferedReader()
                                    while (true) {
                                        val line = input.readLine() ?: break
                                        var length = 0
                                        while (true) {
                                            val header = input.readLine().orEmpty()
                                            if (header.isEmpty()) break
                                            if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                                        }
                                        repeat(length) { input.read() }
                                        // Taken in, and the line goes before the answer.
                                        if (path in line && arrived.incrementAndGet() == 1) break
                                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".toByteArray())
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val client = OkHttpClient.Builder().retryOnConnectionFailure(true).addInterceptor(SendOnce()).build()
            fun post(to: String) = runCatching {
                client.newCall(
                    Request.Builder().url("http://127.0.0.1:${server.localPort}$to").post("{}".toRequestBody()).build(),
                ).execute().use { it.code }
            }
            assertEquals(200, post("/youtubei/v1/browse").getOrThrow())
            post(path)
        }
        return arrived.get()
    }

    @Test fun aPlaylistIsAskedForOnce() {
        assertEquals(1, arrivals("/youtubei/v1/playlist/create"))
        assertEquals(1, arrivals("/youtubei/v1/browse/edit_playlist"))
    }

    @Test fun anythingElseIsAskedForAgain() {
        assertTrue(arrivals("/youtubei/v1/search") > 1)
    }
}
