package app.absentmotion.library.cloud

import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** The app's own entry at Google. It is added when the app is built and never kept in the sources. */
class GoogleClient(val id: String, val secret: String) {
    companion object {
        private val Id = Regex("[0-9]+-[a-z0-9]+\\.apps\\.googleusercontent\\.com")
        private val Secret = Regex("GOCSPX-[A-Za-z0-9_-]+")

        fun parse(text: String): GoogleClient? = Id.find(text)?.value?.let { GoogleClient(it, Secret.find(text)?.value.orEmpty()) }
    }
}

class GoogleTokens(val refresh: String, val access: String, val until: Long)

class SignInRefused : IOException("Sign-in was not allowed")

/** What a sign-in needs to go on after the app was closed under it: the browser comes back to the same address with the same mark. */
class SignInMark(val port: Int, val state: String, val verifier: String, val began: Long)

/** Sign-in on Google's own page: the browser hands a one-time code back to an address only this device can reach. */
class GoogleSignIn(
    private val client: GoogleClient,
    private val page: (ok: Boolean) -> String,
    private val signInPage: String = PAGE,
    private val tokenAddress: String = TOKENS,
    kept: SignInMark? = null,
) : Closeable {
    private val server = ServerSocket().apply {
        reuseAddress = true
        try { bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), kept?.port ?: 0), 16) } catch (e: IOException) { close(); throw e }
    }
    val mark = SignInMark(server.localPort, kept?.state ?: random(24), kept?.verifier ?: random(48), kept?.began ?: System.currentTimeMillis())
    private val back = "http://127.0.0.1:${mark.port}"
    /** The code the browser brought; an empty one is a refusal, null the end of waiting. */
    private val brought = CompletableFuture<String?>()

    val address: String = signInPage + "?" + query(
        "client_id" to client.id, "redirect_uri" to back, "response_type" to "code", "scope" to SCOPE, "state" to mark.state,
        "code_challenge" to encode(MessageDigest.getInstance("SHA-256").digest(mark.verifier.toByteArray(Charsets.US_ASCII))), "code_challenge_method" to "S256",
        "access_type" to "offline", "prompt" to "consent",
    )

    init {
        // Browsers open a connection or two ahead and say nothing on them, so each has a thread of its own.
        thread("google-sign-in") {
            while (!server.isClosed) {
                val socket = try { server.accept() } catch (_: IOException) { break }
                thread("google-sign-in-visit") { runCatching { socket.use(::answer) } }
            }
            brought.complete(null)
        }
    }

    private fun answer(socket: Socket) {
        socket.soTimeout = 60_000
        val line = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty()
        val asked = line.split(' ').getOrNull(1).orEmpty().substringAfter('?', "").split('&').filter { '=' in it }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val mine = asked["state"] == mark.state
        val code = asked["code"].orEmpty()
        val body = (if (mine) page(code.isNotEmpty()) else "").toByteArray()
        try {
            socket.getOutputStream().apply {
                write("HTTP/1.1 ${if (mine) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(body)
                flush()
            }
        } finally {
            if (mine) brought.complete(code)
        }
    }

    /** Waits for the browser to come back, then trades the code for access. */
    fun finish(waitMs: Long = LASTS_MS, cameBack: () -> Unit = {}): GoogleTokens {
        val left = mark.began + waitMs - System.currentTimeMillis()
        val code = try { brought.get(left.coerceAtLeast(1), TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { throw SocketTimeoutException() }
        if (code == null) throw SocketException("the sign-in was closed")
        cameBack()
        if (code.isEmpty()) throw SignInRefused()
        // The code is good for a few minutes, a phone that just came back from the browser may need a moment to reach the network.
        for (pause in longArrayOf(1_000, 3_000, 6_000)) {
            try { return trade(code) } catch (e: CloudFailure) { throw e } catch (e: SignInRefused) { throw e } catch (_: IOException) { Thread.sleep(pause) }
        }
        return trade(code)
    }

    private fun trade(code: String): GoogleTokens {
        val json = form(tokenAddress, "client_id" to client.id, "client_secret" to client.secret, "code" to code, "code_verifier" to mark.verifier, "grant_type" to "authorization_code", "redirect_uri" to back)
        if (SCOPE !in json.optString("scope").split(' ')) throw SignInRefused()
        return tokens(json, json.getString("refresh_token"))
    }

    override fun close() = server.close()

    companion object {
        const val PAGE = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKENS = "https://oauth2.googleapis.com/token"
        const val LASTS_MS = 15 * 60_000L
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"

        fun renew(client: GoogleClient, refresh: String, tokenAddress: String = TOKENS): GoogleTokens =
            tokens(form(tokenAddress, "client_id" to client.id, "client_secret" to client.secret, "refresh_token" to refresh, "grant_type" to "refresh_token"), refresh)

        fun revoke(refresh: String, address: String = "https://oauth2.googleapis.com/revoke") { form(address, "token" to refresh) }

        private fun tokens(json: JSONObject, refresh: String) =
            GoogleTokens(json.optString("refresh_token").ifEmpty { refresh }, json.getString("access_token"), System.currentTimeMillis() + (json.optLong("expires_in", 3600) - 120) * 1000)

        private fun form(address: String, vararg fields: Pair<String, String>): JSONObject {
            val bytes = query(*fields.filter { it.second.isNotEmpty() }.toTypedArray()).toByteArray()
            return cloudCall("POST", address, mapOf("Content-Type" to "application/x-www-form-urlencoded"), bytes.size.toLong(), { it.write(bytes) }).json()
        }

        private fun thread(name: String, work: () -> Unit) { Thread(work, name).apply { isDaemon = true; start() } }
        private fun random(bytes: Int) = encode(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
        private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
