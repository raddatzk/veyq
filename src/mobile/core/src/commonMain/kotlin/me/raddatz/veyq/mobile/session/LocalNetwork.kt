package me.raddatz.veyq.mobile.session

/**
 * Which requests go to the local network, for a platform that keeps an app off it until the person allows it — Android
 * 17's `ACCESS_LOCAL_NETWORK` (inbox #1441, #1449). A self-hosted veyq at home is such a server, so a way in to it must
 * say that the app may not reach it, never time out on it.
 *
 * Android counts the traffic over a broadcast-capable interface (Wi-Fi, Ethernet), never a VPN's or a cellular one's. So
 * the rule is the way's ([withholds]): over a VPN route, or with no Wi-Fi or Ethernet in the way, nothing is local; over
 * one, an address of the private ranges of RFC 1918, link-local, IPv6's unique-local or multicast is, and so is any
 * address on the network's own prefix (on-link: a public IPv6 address at home). A name under `.local` (mDNS, which
 * Android gates as well) is always. Loopback never leaves the device.
 *
 * The platform's client asks [isLocalName] before it resolves a name and [reachable] after; while the permission is
 * withheld, nothing is sent to a local address. [LocalNetworkAsks] decides when the person is asked.
 */
object LocalNetwork {
    /** A request the platform would send onto the local network while the person has not allowed it: nothing was sent. */
    class Withheld(val host: String) : Exception("the local network is not allowed: $host")

    /**
     * The way the platform would send to an address, as its network stack knows it: [overVpn] a VPN's route carries it,
     * [overLan] the network it leaves on is Wi-Fi or Ethernet, [onLink] the address is on that network's own prefix.
     */
    data class Way(val overVpn: Boolean, val overLan: Boolean, val onLink: Boolean = false)

    /** Whether a request to [address] by [way] goes to the local network: nothing over a VPN or without Wi-Fi or Ethernet. */
    fun withholds(address: ByteArray, way: Way): Boolean =
        !way.overVpn && way.overLan && (way.onLink || isLocalAddress(address))

    /** A name resolved on the local network itself (mDNS): `veyq.local`, `veyq.local.`. */
    fun isLocalName(host: String): Boolean = host.trimEnd('.').lowercase().let { it == "local" || it.endsWith(".local") }

    /** An address of the local network's ranges: 4 bytes (IPv4) or 16 (IPv6), as the platform's resolver gives them. */
    fun isLocalAddress(address: ByteArray): Boolean = when (address.size) {
        4 -> isLocalV4(address[0].u(), address[1].u())
        16 -> isLocalV6(address)
        else -> false
    }

    /**
     * What a host resolved to, without the addresses the local network's way would reach ([withholds]), while the local
     * network is withheld: a host with a public address too keeps that one. Throws [Withheld] when nothing is left — the request is refused before it is sent.
     */
    fun <T> reachable(host: String, found: List<T>, bytes: (T) -> ByteArray, way: (T) -> Way): List<T> {
        if (isLocalName(host)) throw Withheld(host)
        val kept = found.filterNot { withholds(bytes(it), way(it)) }
        if (kept.isEmpty() && found.isNotEmpty()) throw Withheld(host)
        return kept
    }

    /** Whether [e] or one of its causes is a [Withheld]: a transport failure the platform's client gives back wrapped. */
    fun withheld(e: Throwable): Boolean {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth++ < 16) {
            if (t is Withheld) return true
            t = t.cause
        }
        return false
    }

    private fun Byte.u(): Int = toInt() and 0xFF

    private fun isLocalV4(a: Int, b: Int): Boolean = when {
        a == 10 -> true // 10/8
        a == 172 && b in 16..31 -> true // 172.16/12
        a == 192 && b == 168 -> true // 192.168/16
        a == 169 && b == 254 -> true // link-local
        a in 224..239 -> true // multicast
        else -> false
    }

    private fun isLocalV6(a: ByteArray): Boolean {
        val first = a[0].u()
        val second = a[1].u()
        return when {
            first and 0xFE == 0xFC -> true // unique-local fc00::/7
            first == 0xFE && second and 0xC0 == 0x80 -> true // link-local fe80::/10
            first == 0xFF -> true // multicast
            // an IPv4-mapped address, ::ffff:a.b.c.d
            (0 until 10).all { a[it].toInt() == 0 } && a[10].u() == 0xFF && a[11].u() == 0xFF -> isLocalV4(a[12].u(), a[13].u())
            else -> false
        }
    }
}
