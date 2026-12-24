package app.absentmotion.library.cloud

import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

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

/** Sign-in on Google's own page: the browser hands a one-time code back to an address only this device can reach. */
class GoogleSignIn(
    private val client: GoogleClient,
    private val page: (ok: Boolean) -> String,
    private val signInPage: String = "https://accounts.google.com/o/oauth2/v2/auth",
    private val tokenAddress: String = "https://oauth2.googleapis.com/token",
) : Closeable {
    private val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    private val state = random(24)
    private val verifier = random(48)
    private val back = "http://127.0.0.1:${server.localPort}"

    val address: String = signInPage + "?" + query(
        "client_id" to client.id, "redirect_uri" to back, "response_type" to "code", "scope" to SCOPE, "state" to state,
        "code_challenge" to encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))), "code_challenge_method" to "S256",
        "access_type" to "offline", "prompt" to "consent",
    )

    /** Waits for the browser to come back, then trades the code for access. */
    fun finish(waitMs: Long = 15 * 60_000L): GoogleTokens {
        val until = System.currentTimeMillis() + waitMs
        while (true) {
            val left = until - System.currentTimeMillis()
            if (left <= 0) throw SocketTimeoutException()
            server.soTimeout = left.toInt()
            val answer = server.accept().use { socket ->
                socket.soTimeout = 10_000
                runCatching {
                    val line = socket.getInputStream().bufferedReader(Charsets.US_ASCII).readLine().orEmpty()
                    val asked = line.split(' ').getOrNull(1).orEmpty().substringAfter('?', "").split('&').filter { '=' in it }
                        .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                    val mine = asked["state"] == state
                    val ok = mine && !asked["code"].isNullOrEmpty()
                    val body = (if (mine) page(ok) else "").toByteArray()
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 ${if (mine) "200 OK" else "404 Not Found"}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(body)
                        flush()
                    }
                    asked.takeIf { mine }
                }.getOrNull()
            } ?: continue
            val code = answer["code"]
            if (code.isNullOrEmpty()) throw SignInRefused()
            return trade(code)
        }
    }

    private fun trade(code: String): GoogleTokens {
        val json = form(tokenAddress, "client_id" to client.id, "client_secret" to client.secret, "code" to code, "code_verifier" to verifier, "grant_type" to "authorization_code", "redirect_uri" to back)
        if (SCOPE !in json.optString("scope").split(' ')) throw SignInRefused()
        return tokens(json, json.getString("refresh_token"))
    }

    override fun close() = server.close()

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"

        fun renew(client: GoogleClient, refresh: String, tokenAddress: String = "https://oauth2.googleapis.com/token"): GoogleTokens =
            tokens(form(tokenAddress, "client_id" to client.id, "client_secret" to client.secret, "refresh_token" to refresh, "grant_type" to "refresh_token"), refresh)

        fun revoke(refresh: String, address: String = "https://oauth2.googleapis.com/revoke") { form(address, "token" to refresh) }

        private fun tokens(json: JSONObject, refresh: String) =
            GoogleTokens(json.optString("refresh_token").ifEmpty { refresh }, json.getString("access_token"), System.currentTimeMillis() + (json.optLong("expires_in", 3600) - 120) * 1000)

        private fun form(address: String, vararg fields: Pair<String, String>): JSONObject {
            val bytes = query(*fields.filter { it.second.isNotEmpty() }.toTypedArray()).toByteArray()
            return cloudCall("POST", address, mapOf("Content-Type" to "application/x-www-form-urlencoded"), bytes.size.toLong(), { it.write(bytes) }).json()
        }

        private fun random(bytes: Int) = encode(ByteArray(bytes).also { SecureRandom().nextBytes(it) })
        private fun encode(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}
