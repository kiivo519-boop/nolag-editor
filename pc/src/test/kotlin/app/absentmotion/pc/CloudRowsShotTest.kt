package app.absentmotion.pc

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.*
import androidx.compose.ui.unit.Density
import app.absentmotion.R
import app.absentmotion.desk.DeskAppState
import app.absentmotion.desk.Strings
import app.absentmotion.library.cloud.CloudSync
import app.absentmotion.library.cloud.CloudView
import app.absentmotion.library.cloud.CloudWork
import app.absentmotion.ui.home.SettingsPage
import app.absentmotion.ui.theme.Am
import app.absentmotion.ui.theme.Palette
import java.io.File
import javax.imageio.ImageIO
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CloudRowsShotTest {
    init { System.setProperty("am.data", File("build/cloud-rows-data").also { it.deleteRecursively(); it.mkdirs() }.absolutePath) }
    private val dir = File("build/ui-shots/cloud").also { it.mkdirs() }

    @Test fun theSettingsOfferSignInAndShowWhatIsGoingOn() {
        val settings = DeskAppState().settings
        val before = Am.palette
        Am.palette = Palette.AbsentMotion
        try {
            CloudSync.pretend(CloudView())
            runSkikoComposeUiTest(size = Size(412 * 2f, 1100 * 2f), density = Density(2f)) {
                setContent { SettingsPage(settings, {}) {} }
                fun shot(name: String) { mainClock.advanceTimeBy(1_000); waitForIdle(); ImageIO.write(onAllNodes(isRoot())[0].captureToImage().toAwtImage(), "png", dir.resolve("$name.png")) }
                shot("1-list")
                onNodeWithText(Strings.get(R.string.cloud_title)).performClick()
                shot("2-signed-out")
                onNodeWithText(Strings.get(R.string.cloud_sign_in)).assertExists()
                CloudSync.pretend(CloudView(signedIn = true, email = "someone@example.com", work = CloudWork.OriginalUp, done = 48L shl 20, total = 310L shl 20))
                shot("3-sending")
                onNodeWithText("someone@example.com").assertExists()
                CloudSync.pretend(CloudView(signedIn = true, email = "someone@example.com", synced = true))
                shot("4-nothing-sent")
                onNodeWithText(Strings.get(R.string.cloud_state_empty)).assertExists()
                onNodeWithText(Strings.get(R.string.cloud_sign_out)).assertExists()
            }
        } finally { Am.palette = before }
    }
}
