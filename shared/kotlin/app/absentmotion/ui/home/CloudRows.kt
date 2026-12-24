package app.absentmotion.ui.home

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.absentmotion.R
import app.absentmotion.export.formatBytes
import app.absentmotion.library.cloud.CloudProblem
import app.absentmotion.library.cloud.CloudSync
import app.absentmotion.library.cloud.CloudView
import app.absentmotion.library.cloud.CloudWork
import app.absentmotion.platform.LocalContext
import app.absentmotion.platform.PlatformFeatures
import app.absentmotion.ui.theme.Am

@Composable
internal fun CloudRows() {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val view = CloudSync.view
    val signIn = { CloudSync.signIn(context) { address -> runCatching { links.openUri(address) } } }
    if (!view.signedIn) {
        ActionRow(stringResource(if (view.signingIn) R.string.cloud_signing_in else R.string.cloud_sign_in), chevron = !view.signingIn, busy = view.signingIn, onClick = signIn)
        if (view.signingIn) {
            Divider(16.dp)
            ActionRow(stringResource(R.string.cancel), chevron = false) { CloudSync.cancelSignIn() }
        }
        CloudNote(stringResource(R.string.cloud_about))
        return
    }
    ActionRow(view.email.ifEmpty { stringResource(R.string.cloud_title) }, chevron = false, busy = view.problem == null && view.work != CloudWork.Idle) { if (view.problem == CloudProblem.SignInAgain) signIn() else CloudSync.syncNow() }
    CloudNote(state(view))
    if (!PlatformFeatures.desktop) {
        Divider(16.dp)
        var mobile by remember { mutableStateOf(CloudSync.mobileOriginals(context)) }
        SwitchRow(stringResource(R.string.cloud_mobile), mobile, enabled = true) { mobile = it; CloudSync.setMobileOriginals(context, it) }
    }
    Divider(16.dp)
    ActionRow(stringResource(R.string.cloud_sync_now), chevron = false) { CloudSync.syncNow() }
    Divider(16.dp)
    ActionRow(stringResource(R.string.cloud_sign_out), chevron = false) { CloudSync.signOut() }
    CloudNote(stringResource(R.string.cloud_about))
}

@Composable
private fun CloudNote(text: String) = Text(text, Modifier.padding(start = 18.dp, end = 18.dp, top = 2.dp, bottom = 12.dp), color = Am.HomeMid, fontSize = 13.sp, lineHeight = 18.sp)

@Composable
private fun state(view: CloudView): String {
    val moved = "${formatBytes(view.done)} / ${formatBytes(view.total)}"
    return when (view.problem) {
        CloudProblem.Offline -> stringResource(R.string.cloud_state_offline)
        CloudProblem.DriveFull -> stringResource(R.string.cloud_state_full)
        CloudProblem.NoRoom -> stringResource(R.string.cloud_state_room)
        CloudProblem.SignInAgain -> stringResource(R.string.cloud_state_again)
        CloudProblem.DriveOff -> stringResource(R.string.cloud_state_drive_off)
        CloudProblem.Other -> stringResource(R.string.cloud_state_error)
        null -> when (view.work) {
            CloudWork.Projects -> stringResource(R.string.cloud_state_projects)
            CloudWork.LightUp -> stringResource(R.string.cloud_state_small)
            CloudWork.OriginalUp -> stringResource(R.string.cloud_state_originals, moved)
            CloudWork.Down -> stringResource(R.string.cloud_state_receiving, moved)
            CloudWork.Idle -> when {
                !view.synced -> stringResource(R.string.cloud_state_projects)
                view.projects == 0 -> stringResource(R.string.cloud_state_empty)
                else -> stringResource(R.string.cloud_state_done, view.projects)
            }
        }
    }
}
