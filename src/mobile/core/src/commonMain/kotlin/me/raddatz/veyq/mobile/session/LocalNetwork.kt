package me.raddatz.veyq.mobile.session

/**
 * Which servers are on the local network, for a platform that keeps an app off it until the person allows it — Android
 * 17's `ACCESS_LOCAL_NETWORK` (inbox #1441). A self-hosted veyq at home is such a server, so its sign-in must say that the
 * app may not reach it, never time out on it.
 *
 * Android decides by the interface the traffic leaves on (a broadcast-capable one: Wi-Fi, Ethernet; not cellular, not a
 * VPN), which no app knows before it connects. So the rule here is the address's: the private ranges of RFC 1918,
 * link-local, IPv6's unique-local, multicast, and a name under `.local` (mDNS, which Android gates as well). Loopback
 * leaves on no broadcast interface and is not local; nor is CGNAT's `100.64/10`, a carrier's or a VPN's. A server at a
 * public address on the person's own network is missed by it, and waits out its timeout as before.
 *
 * The platform's client asks [isLocalName] before it resolves a name and [reachable] after; while the permission is
 * withheld, nothing is sent to a local address.
 */
object LocalNetwork {
    /** A request the platform would send onto the local network while the person has not allowed it: nothing was sent. */
    class Withheld(val host: String) : Exception("the local network is not allowed: $host")

    /** A name resolved on the local network itself (mDNS): `veyq.local`, `veyq.local.`. */
    fun isLocalName(host: String): Boolean = host.trimEnd('.').lowercase().let { it == "local" || it.endsWith(".local") }

    /** An address on the local network: 4 bytes (IPv4) or 16 (IPv6), as the platform's resolver gives them. */
    fun isLocalAddress(address: ByteArray): Boolean = when (address.size) {
        4 -> isLocalV4(address[0].u(), address[1].u())
        16 -> isLocalV6(address)
        else -> false
    }

    /**
     * What a host resolved to, without its local addresses, while the local network is withheld: a host with a public
     * address too keeps that one. Throws [Withheld] when nothing is left — the request is refused before it is sent.
     */
    fun <T> reachable(host: String, found: List<T>, bytes: (T) -> ByteArray): List<T> {
        if (isLocalName(host)) throw Withheld(host)
        val kept = found.filterNot { isLocalAddress(bytes(it)) }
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
