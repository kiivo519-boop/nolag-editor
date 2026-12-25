package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import app.absentmotion.R
import app.absentmotion.desk.DeskApp
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.library.ProjectStore
import app.absentmotion.library.cloud.CloudDevice
import app.absentmotion.library.cloud.CloudEngine
import app.absentmotion.library.cloud.CloudFiles
import app.absentmotion.library.cloud.CloudHost
import app.absentmotion.library.cloud.CloudPlaces
import app.absentmotion.library.cloud.CloudSync
import app.absentmotion.library.cloud.DriveApi
import app.absentmotion.library.cloud.GoogleClient
import app.absentmotion.library.cloud.GoogleSignIn
import app.absentmotion.model.Scene
import app.absentmotion.platform.Context
import app.absentmotion.ui.home.SettingsPage
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The computer's own windows from the home screen on: settings, sign-in, a project of the phone in the list. */
@OptIn(ExperimentalTestApi::class)
class CloudDeskTest {
    init {
        System.setProperty("am.data", File("build/cloud-desk-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath)
        System.setProperty("am.preload", "off")
        System.setProperty("am.onboarding", "done")
        System.setProperty("am.whatsNew", "off")
    }
    private val dir = File("build/ui-shots/cloud").also { it.mkdirs() }

    private fun project(title: String) = Scene.parse("""<scene title="$title" width="1080" height="1920" fps="30" totalTime="2000" bgcolor="#ff000000"><shape id="1" label="v" startTime="0" endTime="2000" fillType="color" s=".rect"><transform><location value="540,960"/></transform><fillColor value="#ffff0000"/><property name="size" type="vec2" value="400,400"/></shape></scene>""")

    @Test fun signsInFromTheSettingsWindowAndShowsThePhonesProjectAtHome() {
        val drive = FakeDrive()
        val google = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { x ->
                val bytes = """{"access_token":"good","refresh_token":"r1","expires_in":3599,"scope":"${GoogleSignIn.SCOPE}"}""".toByteArray()
                x.requestBody.readBytes(); x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }
            }
            start()
        }
        val phone = object : Context() {
            private val root = Files.createTempDirectory("cloud-desk-phone").toFile()
            override val filesDir get() = File(root, "files").apply { mkdirs() }
            override val cacheDir get() = File(root, "cache").apply { mkdirs() }
        }
        val engine = CloudEngine(File(phone.filesDir, "cloud"), CloudFiles(phone, { null }, { false }), DriveApi({ "good" }, drive.base), CloudDevice("phone", "phone", false))
        engine.touched(ProjectStore(phone).create(project("Made on the phone")))
        runBlocking { engine.flush(); var rounds = 0; while (engine.pass()) check(rounds++ < 20) }

        var opened: String? = null
        CloudSync.places = CloudPlaces(GoogleClient("1-a.apps.googleusercontent.com", "GOCSPX-x"), tokens = "http://127.0.0.1:${google.address.port}/token", drive = drive.base)
        CloudSync.host = object : CloudHost {
            override fun open(context: Context, address: String): Boolean { opened = address; return true }
            override fun waiting(on: Boolean) = Unit
            override fun back() = Unit
        }
        try {
            runSkikoComposeUiTest(size = Size(1280f, 800f)) {
                val desk = DeskAppState()
                setContent { DeskApp(desk) }
                fun shot(name: String) { mainClock.advanceTimeBy(1_100); waitForIdle(); ImageIO.write(onAllNodes(isRoot()).onFirst().captureToImage().toAwtImage(), "png", dir.resolve("$name.png")) }
                fun shown(text: String) = waitUntil(timeoutMillis = 30_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
                waitUntil(timeoutMillis = 20_000) { CloudSync.available }
                mainClock.advanceTimeBy(1_000)
                onAllNodes(hasText(Strings.get(R.string.settings)) or hasContentDescription(Strings.get(R.string.settings))).filter(hasClickAction()).onFirst().performClick()
                waitUntil(timeoutMillis = 10_000) { desk.settingsOpen }
                shown(Strings.get(R.string.cloud_title))
                onAllNodesWithText(Strings.get(R.string.cloud_title)).onFirst().performClick()
                shown(Strings.get(R.string.cloud_sign_in))
                shot("pc-1-sign-in")
                onNodeWithText(Strings.get(R.string.cloud_sign_in)).performClick()
                waitUntil(timeoutMillis = 10_000) { opened != null }
                shown(Strings.get(R.string.cloud_signing_in))
                shot("pc-2-in-the-browser")

                val asked = opened!!.substringAfter('?').split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                val visit = URI(asked.getValue("redirect_uri") + "/?state=" + asked["state"] + "&code=c").toURL().openConnection() as HttpURLConnection
                assertEquals(200, visit.responseCode)
                shown("someone@example.com")
                waitUntil(timeoutMillis = 30_000) { desk.store.list().any { it.title == "Made on the phone" } }
                waitUntil(timeoutMillis = 30_000) { CloudSync.view.synced }
                shot("pc-3-signed-in")
                runOnIdle { desk.settingsOpen = false }
                shown("Made on the phone")
                shot("pc-4-home")

                val before = drive.files.size
                val mine = desk.store.create(project("Made on the PC"))
                CloudSync.saved(mine)
                CloudSync.syncNow()
                waitUntil(timeoutMillis = 30_000) { drive.files.size > before }

                for (page in SettingsPage.entries) {
                    runOnIdle { desk.openSettings(page) }
                    waitForIdle()
                    if (page == SettingsPage.Playback) { shown(Strings.get(R.string.settings_fps_counter)); shot("pc-5-fps-counter") }
                    if (page == SettingsPage.Crash) { shown(Strings.get(R.string.work_log)); shot("pc-6-work-log") }
                    runOnIdle { desk.settingsOpen = false }
                    mainClock.advanceTimeBy(300)
                }
            }
            assertTrue(drive.asked.isNotEmpty())
        } finally {
            CloudSync.signOut()
            CloudSync.places = CloudPlaces()
            CloudSync.host = null
            google.stop(0)
            drive.close()
        }
    }
}
