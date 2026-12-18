package me.raddatz.veyq.mobile.android.core

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.raddatz.veyq.mobile.android.R
import me.raddatz.veyq.mobile.session.SessionModel
import me.raddatz.veyq.mobile.words.Msg

/**
 * The process's one ask for the local network (Android 17, inbox #1441 and #1449), drawn by each activity's root: the
 * system's prompt while core's [me.raddatz.veyq.mobile.session.LocalNetworkAsks] asks — whichever way in was withheld,
 * a sign-in, a TV's QR sign-in, a received link, a device link, the recovery's ask —, and a refusal no press started
 * said once, with the way to veyq's page in the system settings, where Android lists it as Nearby devices.
 */
@Composable
fun LocalNetworkAskHost() {
    val asks = LocalNetworkGate.asks
    val state by asks.state.collectAsState()
    val context = LocalContext.current
    // one prompt in flight: a rotation while the system's prompt shows must not ask a second time
    var prompting by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        prompting = false
        asks.answered(granted)
    }
    LaunchedEffect(state.asking) {
        if (state.asking && !prompting) {
            if (LocalNetworkGate.allowed(context)) asks.answered(true)
            else {
                prompting = true
                launcher.launch(LocalNetworkGate.PERMISSION)
            }
        }
    }
    if (state.says) AlertDialog(
        onDismissRequest = asks::said,
        text = { Text(say(Msg.SIGNIN_ERROR_LOCAL_NETWORK), modifier = Modifier.testTag("local-network-said")) },
        confirmButton = { TextButton(onClick = asks::said) { Text(stringResource(R.string.ok)) } },
        dismissButton = {
            TextButton(onClick = {
                asks.said()
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }) { Text(stringResource(R.string.local_network_settings)) }
        },
    )
}

/**
 * A sign-in's or an unlock's part in it: where its [error] is the core's word for a withheld local network
 * ([SessionModel.asksLocalNetwork]) the person pressed for a server at home, so the host asks — again after a refusal —
 * and once allowed [onAllowed] sends the same sign-in or unlock again.
 */
@Composable
fun LocalNetworkFailed(error: Msg?, onAllowed: () -> Unit = {}) {
    val asks = LocalNetworkGate.asks
    val state by asks.state.collectAsState()
    val failed = SessionModel.asksLocalNetwork(error)
    val again by rememberUpdatedState(onAllowed)
    // the grant round this failure saw: a later one is the person's answer to it
    val seen = remember(failed) { state.granted }
    // reported once per failure: a rotation does not ask again, the next press's failure does (it clears the error first)
    var reported by rememberSaveable(failed) { mutableStateOf(false) }
    LaunchedEffect(failed) { if (failed && !reported) { reported = true; asks.failed() } }
    LaunchedEffect(state.granted) { if (failed && state.granted > seen) again() }
}
