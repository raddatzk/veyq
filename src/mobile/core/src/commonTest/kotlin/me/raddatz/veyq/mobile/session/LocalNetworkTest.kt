package me.raddatz.veyq.mobile.session

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Which servers are on the local network an Android 17 app may not reach unasked (inbox #1441), and what is kept of a host. */
class LocalNetworkTest {
    private fun v4(text: String) = text.split('.').map { it.toInt().toByte() }.toByteArray()

    private fun v6(vararg groups: Int): ByteArray =
        groups.flatMap { listOf((it shr 8).toByte(), it.toByte()) }.toByteArray().also { require(it.size == 16) }

    @Test
    fun the_private_link_local_and_multicast_ranges_are_local() {
        for (a in listOf(
            "10.0.0.1", "10.0.2.2", "10.255.255.255", "172.16.0.1", "172.31.255.255", "192.168.0.1", "192.168.178.20",
            "169.254.1.1", "224.0.0.251", "239.255.255.250",
        )) assertTrue(LocalNetwork.isLocalAddress(v4(a)), a)
    }

    @Test
    fun loopback_cgnat_and_public_addresses_are_not() {
        for (a in listOf(
            "127.0.0.1", "8.8.8.8", "172.15.255.255", "172.32.0.1", "192.167.1.1", "192.169.0.1", "100.64.0.1",
            "100.127.255.254", "169.253.0.1", "11.0.0.1", "0.0.0.0",
        )) assertFalse(LocalNetwork.isLocalAddress(v4(a)), a)
    }

    @Test
    fun ipv6_unique_local_link_local_multicast_and_a_mapped_private_address_are_local() {
        assertTrue(LocalNetwork.isLocalAddress(v6(0xfd12, 0x3456, 0, 0, 0, 0, 0, 1)))
        assertTrue(LocalNetwork.isLocalAddress(v6(0xfc00, 0, 0, 0, 0, 0, 0, 1)))
        assertTrue(LocalNetwork.isLocalAddress(v6(0xfe80, 0, 0, 0, 0x1, 0x2, 0x3, 0x4)))
        assertTrue(LocalNetwork.isLocalAddress(v6(0xfebf, 0, 0, 0, 0, 0, 0, 1)))
        assertTrue(LocalNetwork.isLocalAddress(v6(0xff02, 0, 0, 0, 0, 0, 0, 0xfb)))
        assertTrue(LocalNetwork.isLocalAddress(v6(0, 0, 0, 0, 0, 0xffff, 0xc0a8, 0x0001))) // ::ffff:192.168.0.1
        assertFalse(LocalNetwork.isLocalAddress(v6(0, 0, 0, 0, 0, 0xffff, 0x0808, 0x0808))) // ::ffff:8.8.8.8
        assertFalse(LocalNetwork.isLocalAddress(v6(0, 0, 0, 0, 0, 0, 0, 1))) // ::1
        assertFalse(LocalNetwork.isLocalAddress(v6(0x2001, 0xdb8, 0, 0, 0, 0, 0, 1)))
        assertFalse(LocalNetwork.isLocalAddress(v6(0xfec0, 0, 0, 0, 0, 0, 0, 1))) // past fe80::/10
        assertFalse(LocalNetwork.isLocalAddress(ByteArray(5)))
    }

    @Test
    fun a_name_under_local_is_local_others_are_not() {
        for (h in listOf("veyq.local", "VEYQ.Local", "home.veyq.local.", "local")) assertTrue(LocalNetwork.isLocalName(h), h)
        for (h in listOf("veyq.localhost", "localhost", "veyq.example", "local.example", "mylocal")) assertFalse(LocalNetwork.isLocalName(h), h)
    }

    @Test
    fun a_host_keeps_its_public_addresses_and_one_with_none_left_is_withheld() {
        val public = v4("203.0.113.7")
        val home = v4("192.168.1.5")
        assertEquals(listOf(public), LocalNetwork.reachable("veyq.example", listOf(home, public)) { it })
        assertEquals(listOf(public), LocalNetwork.reachable("veyq.example", listOf(public)) { it })
        assertEquals(emptyList(), LocalNetwork.reachable("nothing.example", emptyList<ByteArray>()) { it })
        val e = assertFailsWith<LocalNetwork.Withheld> { LocalNetwork.reachable("veyq.home", listOf(home)) { it } }
        assertEquals("veyq.home", e.host)
        // a .local name is withheld before anything is resolved
        assertFailsWith<LocalNetwork.Withheld> { LocalNetwork.reachable("veyq.local", listOf(public)) { it } }
    }

    @Test
    fun a_withheld_request_is_found_through_its_causes() {
        assertTrue(LocalNetwork.withheld(LocalNetwork.Withheld("h")))
        assertTrue(LocalNetwork.withheld(RuntimeException("a", IllegalStateException("b", LocalNetwork.Withheld("h")))))
        assertFalse(LocalNetwork.withheld(RuntimeException("timeout")))
    }
}
