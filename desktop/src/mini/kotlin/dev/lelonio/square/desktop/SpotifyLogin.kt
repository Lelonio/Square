package dev.lelonio.square.desktop

import org.json.JSONObject
import java.awt.Desktop
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Sign-in in the computer's own browser: Authorization Code with PKCE, with the
 * same client id, redirect and scopes as the Android app's SpotifyOAuth.
 *
 * Only needed once. The engine keeps the credential the access point gives it,
 * so no token is stored here.
 */
object SpotifyLogin {
    const val CLIENT_ID = "65b708073fc0480ea92a077233ca87bd"
    private const val PORT = 5588
    private const val REDIRECT = "http://127.0.0.1:$PORT/login"
    private const val SCOPES = "app-remote-control playlist-modify playlist-modify-private " +
        "playlist-modify-public playlist-read playlist-read-collaborative playlist-read-private " +
        "streaming user-follow-modify user-follow-read user-library-modify user-library-read " +
        "user-modify user-modify-playback-state user-modify-private user-personalized " +
        "user-read-currently-playing user-read-email user-read-play-history " +
        "user-read-playback-position user-read-playback-state user-read-private " +
        "user-read-recently-played user-top-read"

    /** Blocks until the browser comes back, or two minutes. Returns an access token. */
    fun authorize(): String {
        val verifier = random(64)
        val state = random(16)
        val challenge = encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        ServerSocket().use { server ->
            server.reuseAddress = true
            server.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 8)
            server.soTimeout = 120_000
            Desktop.getDesktop().browse(
                URI(
                    "https://accounts.spotify.com/authorize?" + form(
                        "client_id" to CLIENT_ID,
                        "response_type" to "code",
                        "redirect_uri" to REDIRECT,
                        "scope" to SCOPES,
                        "code_challenge_method" to "S256",
                        "code_challenge" to challenge,
                        "state" to state,
                    ),
                ),
            )
            val answer = await(server)
            check(answer["state"] == state) { "The sign-in answer was not for this request" }
            val code = answer["code"] ?: error("Sign-in refused: ${answer["error"]}")
            return exchange(code, verifier)
        }
    }

    /** Browsers open spare connections and ask for icons; only `/login` counts. */
    private fun await(server: ServerSocket): Map<String, String> {
        while (true) {
            server.accept().use { socket ->
                socket.soTimeout = 5_000
                val target = runCatching { socket.getInputStream().bufferedReader().readLine() }
                    .getOrNull()?.split(' ')?.getOrNull(1)
                if (target != null && target.startsWith("/login")) {
                    val page = "<html><body><h2>Signed in. You can return to Square.</h2></body></html>"
                    socket.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n" +
                            "Content-Length: ${page.length}\r\nConnection: close\r\n\r\n$page").toByteArray(),
                    )
                    return target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
                        it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8)
                    }
                }
            }
        }
    }

    private fun exchange(code: String, verifier: String): String {
        val request = HttpRequest.newBuilder(URI("https://accounts.spotify.com/api/token"))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(
                HttpRequest.BodyPublishers.ofString(
                    form(
                        "grant_type" to "authorization_code",
                        "code" to code,
                        "redirect_uri" to REDIRECT,
                        "client_id" to CLIENT_ID,
                        "code_verifier" to verifier,
                    ),
                ),
            )
            .build()
        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Spotify refused the sign-in (${response.statusCode()})" }
        return JSONObject(response.body()).getString("access_token")
    }

    private fun form(vararg fields: Pair<String, String>) =
        fields.joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }

    private fun random(bytes: Int) = encode(ByteArray(bytes).also(SecureRandom()::nextBytes))

    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
