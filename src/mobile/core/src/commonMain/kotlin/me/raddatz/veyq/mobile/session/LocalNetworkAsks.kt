package me.raddatz.veyq.mobile.session

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * When the person is asked for the local network (Android 17's `ACCESS_LOCAL_NETWORK`, inbox #1449): one ask for every
 * way to a server at home — a sign-in, an unlock, a TV's QR sign-in, a received link, device linking, the recovery's ask —
 * since each of those fails at once when the platform's client withholds its request ([LocalNetwork]). One per process;
 * the platform shows the system's prompt while [State.asking] and reports [answered].
 *
 * - A request the client withheld ([withheld]) asks, unless an ask is open or the person refused in this process: a poll
 *   or a retry does not ask again behind a refusal.
 * - A sign-in or an unlock that failed on it ([failed]: the person pressed) asks again, refused or not; its own error
 *   already says why ([SessionModel.asksLocalNetwork]).
 * - A refusal of an ask no press started is said once ([State.says]), beside the flow's own failure, which names only
 *   *unreachable*: the platform shows `Msg.SIGNIN_ERROR_LOCAL_NETWORK` until [said].
 * - A grant moves [State.granted]: a sign-in or an unlock that failed on it is sent again.
 */
class LocalNetworkAsks {
    data class State(
        val asking: Boolean = false,
        val says: Boolean = false,
        /** How often the person allowed it in this process: a screen that failed on it sends again when this moves. */
        val granted: Int = 0,
        internal val refused: Boolean = false,
        internal val byPerson: Boolean = false,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** The client refused a request to the local network unsent (any thread). */
    fun withheld() = _state.update { if (it.asking || it.refused) it else it.copy(asking = true, byPerson = false) }

    /** A sign-in or an unlock the person pressed failed on the local network. */
    fun failed() = _state.update { it.copy(asking = true, byPerson = true) }

    /** The person's answer to the system's prompt, or [granted] at once where the platform already allows it. */
    fun answered(granted: Boolean) = _state.update {
        if (!it.asking) it
        else State(
            asking = false,
            says = !granted && !it.byPerson,
            granted = it.granted + if (granted) 1 else 0,
            refused = !granted,
        )
    }

    /** The platform closed the refusal's words. */
    fun said() = _state.update { it.copy(says = false) }
}
