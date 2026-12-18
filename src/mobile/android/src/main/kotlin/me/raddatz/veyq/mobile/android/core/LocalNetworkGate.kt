package me.raddatz.veyq.mobile.android.core

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import me.raddatz.veyq.mobile.session.LocalNetwork
import me.raddatz.veyq.mobile.session.LocalNetworkAsks
import okhttp3.Dns
import okhttp3.Interceptor
import java.io.IOException
import java.net.InetAddress

/**
 * Android 17 keeps an app that targets SDK 37 off the local network until the person allows `ACCESS_LOCAL_NETWORK`, and a
 * connection it keeps off does not fail — it times out (inbox #1441). So while the permission is not held, the app's
 * client sends nothing the core counts as the local network ([LocalNetwork.withholds], by the way this device would take
 * to the address, [way]): the request fails at once, its cause the core's [LocalNetwork.Withheld], and [asks] is told, so
 * the activity asks ([LocalNetworkAskHost]) whatever way in pressed for it (inbox #1449).
 *
 * Both of OkHttp's ways to a host pass here: a name through [dns] (the debug build's resolver or the system's), and an
 * address typed as the server through [interceptor], since OkHttp never asks its `Dns` for an IP literal. Before SDK 37
 * the permission does not exist, and an app that holds INTERNET reaches the local network unasked.
 */
// it holds the application's context only ([install]), which lives as long as the process
@android.annotation.SuppressLint("StaticFieldLeak")
object LocalNetworkGate {
    /** Android 17's API level, the first that withholds the local network. */
    private const val ANDROID_17 = 37

    /** The permission's name, `Manifest.permission.ACCESS_LOCAL_NETWORK`: spelled out, since the field is API 37's. */
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /** The process's one ask (core's rules): every activity draws it, every withheld request feeds it. */
    val asks = LocalNetworkAsks()

    /** The application's context, which lives as long as the process: no activity is held. */
    private lateinit var app: Context

    /** Called once by the process ([me.raddatz.veyq.mobile.android.VeyqApplication]) before any client is made. */
    fun install(context: Context) {
        app = context.applicationContext
    }

    /** Whether the app may reach the local network now: always before Android 17, else once the person allowed it. */
    fun allowed(context: Context = app): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17 ||
            context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** [inner] (the debug build's resolver, else the system's), keeping only what the app may reach. */
    fun dns(inner: Dns): Dns = Dns { host ->
        if (allowed()) inner.lookup(host)
        else {
            // a .local name is refused before it is resolved: its mDNS lookup is the local network's too
            if (LocalNetwork.isLocalName(host)) throw withheld(LocalNetwork.Withheld(host))
            try {
                LocalNetwork.reachable(host, inner.lookup(host), { it.address }, ::way)
            } catch (e: LocalNetwork.Withheld) {
                throw withheld(e)
            }
        }
    }

    /** An application interceptor for a server typed as an address: it never reaches [dns]. */
    val interceptor = Interceptor { chain ->
        val host = chain.request().url.host
        if (!allowed() && isLiteral(host)) {
            try {
                // a literal is parsed, never resolved
                LocalNetwork.reachable(host, listOf(InetAddress.getByName(host)), { it.address }, ::way)
            } catch (e: LocalNetwork.Withheld) {
                throw withheld(e)
            }
        }
        chain.proceed(chain.request())
    }

    /**
     * The way this device would take to [address], from the active network: a VPN whose route carries it, or else whether
     * that network is Wi-Fi or Ethernet and the address is on one of its own prefixes (a route without a gateway). Where
     * the system says nothing, the way is taken to be a home network's: withheld rather than left to time out.
     */
    private fun way(address: InetAddress): LocalNetwork.Way = try {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val network = cm?.activeNetwork
        val caps = network?.let(cm::getNetworkCapabilities)
        val routes = network?.let(cm::getLinkProperties)?.routes.orEmpty()
        when {
            cm == null || caps == null -> HOME
            // a VPN's route carries it: Android never counts a VPN as the local network
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && routes.any { it.matches(address) } ->
                LocalNetwork.Way(overVpn = true, overLan = true)
            else -> LocalNetwork.Way(
                overVpn = false,
                // a split VPN that leaves this address to the network under it: that network is not known here
                overLan = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
                onLink = routes.any { !it.hasGateway() && !it.isDefaultRoute && it.matches(address) },
            )
        }
    } catch (e: SecurityException) {
        HOME
    }

    private val HOME = LocalNetwork.Way(overVpn = false, overLan = true)

    /** OkHttp's host of an IP literal: dotted IPv4, or IPv6 without its brackets. */
    private fun isLiteral(host: String): Boolean = ':' in host || IPV4.matches(host)

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /**
     * An asynchronous call's interceptor and resolver must throw an IOException: the core finds [cause] through it. The
     * process's ask is told, from the call's own thread.
     */
    private fun withheld(cause: LocalNetwork.Withheld): IOException {
        asks.withheld()
        return IOException(cause.message, cause)
    }
}
