package me.raddatz.veyq.mobile.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** One ask for every way to a server at home on Android 17 (inbox #1449): when it is asked, said and granted. */
class LocalNetworkAsksTest {
    @Test
    fun a_withheld_request_asks_once_and_a_refusal_is_said_once_with_no_ask_behind_it() {
        val a = LocalNetworkAsks()
        a.withheld()
        assertTrue(a.state.value.asking)
        a.withheld() // a second request while the prompt shows: still one ask
        a.answered(false)
        assertFalse(a.state.value.asking)
        assertTrue(a.state.value.says, "a refusal no press started is said")
        a.said()
        assertFalse(a.state.value.says)
        // a poll or a retry behind the refusal asks nothing
        a.withheld()
        assertFalse(a.state.value.asking)
    }

    @Test
    fun a_failed_sign_in_asks_again_behind_a_refusal_and_its_refusal_is_not_said_twice() {
        val a = LocalNetworkAsks()
        a.withheld()
        a.answered(false)
        a.said()
        a.failed()
        assertTrue(a.state.value.asking, "the person pressed: asked again")
        a.answered(false)
        assertFalse(a.state.value.says, "the sign-in's own error says it")
    }

    @Test
    fun a_withheld_request_the_sign_in_then_reports_is_the_persons_and_a_grant_moves_the_round() {
        val a = LocalNetworkAsks()
        a.withheld() // the client refused the sign-in's request first
        a.failed() // then the sign-in showed the word
        a.answered(false)
        assertFalse(a.state.value.says)
        a.failed()
        a.answered(true)
        assertEquals(1, a.state.value.granted)
        assertFalse(a.state.value.says)
        // allowed: a request withheld later (the permission revoked in Settings) asks again
        a.withheld()
        assertTrue(a.state.value.asking)
    }

    @Test
    fun an_answer_with_no_ask_open_changes_nothing() {
        val a = LocalNetworkAsks()
        a.answered(true)
        assertEquals(LocalNetworkAsks.State(), a.state.value)
    }
}
