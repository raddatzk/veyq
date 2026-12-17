package me.raddatz.veyq.mobile.android.core

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import me.raddatz.veyq.mobile.session.SessionModel
import me.raddatz.veyq.mobile.words.Msg

/**
 * The system's prompt for the local network (Android 17, inbox #1441), asked where a sign-in's or an unlock's [error] is
 * the core's word for it ([SessionModel.asksLocalNetwork]): the person just pressed for a server at home. Once allowed,
 * [onAllowed] sends the same sign-in or unlock again; a refusal — or a system that no longer asks, which answers refused
 * at once — leaves the core's error standing, which says where to allow it. Asked once per failure: a rotation does not
 * ask again, the next press's failure does.
 */
@Composable
fun LocalNetworkAsk(error: Msg?, onAllowed: () -> Unit = {}) {
    val asks = SessionModel.asksLocalNetwork(error)
    val allowed by rememberUpdatedState(onAllowed)
    // reset by each new failure: a press clears the error while it works, so `asks` turns false and back
    var asked by rememberSaveable(asks) { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) allowed()
    }
    LaunchedEffect(asks) {
        if (asks && !asked && !LocalNetworkGate.allowed()) {
            asked = true
            launcher.launch(LocalNetworkGate.PERMISSION)
        }
    }
}
