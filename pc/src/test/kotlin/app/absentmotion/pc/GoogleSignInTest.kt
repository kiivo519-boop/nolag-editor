package app.absentmotion.pc

import app.absentmotion.library.cloud.CloudFailure
import app.absentmotion.library.cloud.GoogleClient
import app.absentmotion.library.cloud.GoogleSignIn
import app.absentmotion.library.cloud.SignInRefused
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class GoogleSignInTest {
    private val asked = ArrayList<Map<String, String>>()
    @Volatile private var answer = 200 to """{"access_token":"a1","refresh_token":"r1","expires_in":3599,"scope":"${GoogleSignIn.SCOPE}"}"""
    private val google = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            asked += fields(x.requestBody.readBytes().toString(Charsets.UTF_8))
            val bytes = answer.second.toByteArray()
            x.sendResponseHeaders(answer.first, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val token = "http://127.0.0.1:${google.address.port}/token"
    private val client = GoogleClient.parse("Client ID\n123-abc.apps.googleusercontent.com  Client secret: GOCSPX-x_y-1\n")!!
    private val pool = Executors.newCachedThreadPool()

    @After fun stop() { google.stop(0); pool.shutdownNow() }

    private fun fields(text: String) = text.split('&').filter { '=' in it }.associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
    private fun visit(address: String): Pair<Int, String> {
        val c = URI(address).toURL().openConnection() as HttpURLConnection
        return c.responseCode to (if (c.responseCode < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
    }

    @Test fun `the browser's code is traded for access and strangers are ignored`() {
        assertEquals("123-abc.apps.googleusercontent.com", client.id)
        assertEquals("GOCSPX-x_y-1", client.secret)
        GoogleSignIn(client, { if (it) "good" else "bad" }, tokenAddress = token).use { signIn ->
            val sent = fields(signIn.address.substringAfter('?'))
            assertEquals("https://www.googleapis.com/auth/drive.file", sent["scope"])
            val result = pool.submit(Callable { signIn.finish() })
            assertEquals(404, visit(sent.getValue("redirect_uri") + "/favicon.ico").first)
            assertEquals(404, visit(sent.getValue("redirect_uri") + "/?state=other&code=theirs").first)
            assertEquals(200 to "good", visit(sent.getValue("redirect_uri") + "/?state=${sent["state"]}&code=4%2Fone"))
            assertEquals("r1", result.get().refresh)
            val trade = asked.single()
            assertEquals("4/one", trade["code"])
            assertEquals(sent["redirect_uri"], trade["redirect_uri"])
            assertEquals(sent["code_challenge"], Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(trade.getValue("code_verifier").toByteArray())))
        }
    }

    @Test fun `a sign-in goes on after the app was closed under it`() {
        val first = GoogleSignIn(client, { "$it" }, tokenAddress = token)
        val sent = fields(first.address.substringAfter('?'))
        first.close()
        assertThrows(java.io.IOException::class.java) { visit(sent.getValue("redirect_uri") + "/?state=${sent["state"]}&code=c") }
        GoogleSignIn(client, { "$it" }, tokenAddress = token, kept = first.mark).use { again ->
            assertEquals(first.address, again.address)
            // A connection that a browser opened ahead and says nothing on holds nobody up.
            java.net.Socket("127.0.0.1", again.mark.port).use {
                val result = pool.submit(Callable { again.finish() })
                assertEquals(200 to "true", visit(sent.getValue("redirect_uri") + "/?state=${sent["state"]}&code=c"))
                assertEquals("r1", result.get(20, java.util.concurrent.TimeUnit.SECONDS).refresh)
                assertEquals("the page can be loaded again", 200 to "true", visit(sent.getValue("redirect_uri") + "/?state=${sent["state"]}&code=c"))
            }
        }
        val old = app.absentmotion.library.cloud.SignInMark(0, "s", "v", System.currentTimeMillis() - GoogleSignIn.LASTS_MS)
        GoogleSignIn(client, { "$it" }, tokenAddress = token, kept = old).use { assertThrows(java.net.SocketTimeoutException::class.java) { it.finish() } }
    }

    @Test fun `a refusal and an ended sign-in are told apart`() {
        GoogleSignIn(client, { "$it" }, tokenAddress = token).use { signIn ->
            val sent = fields(signIn.address.substringAfter('?'))
            val result = pool.submit(Callable { assertThrows(SignInRefused::class.java) { signIn.finish() } })
            assertEquals(200 to "false", visit(sent.getValue("redirect_uri") + "/?state=${sent["state"]}&error=access_denied"))
            result.get()
        }
        assertEquals("a1", GoogleSignIn.renew(client, "r0", token).access)
        assertEquals("r0", asked.last()["refresh_token"])
        answer = 400 to """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}"""
        assertTrue(assertThrows(CloudFailure::class.java) { GoogleSignIn.renew(client, "r0", token) }.signedOut)
    }
}
