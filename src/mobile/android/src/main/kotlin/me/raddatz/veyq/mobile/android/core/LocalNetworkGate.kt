package me.raddatz.veyq.mobile.android.core

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import me.raddatz.veyq.mobile.session.LocalNetwork
import okhttp3.Dns
import okhttp3.Interceptor
import java.io.IOException
import java.net.InetAddress

/**
 * Android 17 keeps an app that targets SDK 37 off the local network until the person allows `ACCESS_LOCAL_NETWORK`, and a
 * connection it keeps off does not fail — it times out (inbox #1441). So while the permission is not held, the app's
 * client sends nothing to a local address (the core's [LocalNetwork]): the request fails at once, its cause the core's
 * [LocalNetwork.Withheld], which the sign-in and the unlock say and ask for ([LocalNetworkAsk]).
 *
 * Both of OkHttp's ways to a host pass here: a name through [dns] (the debug build's resolver or the system's), and an
 * address typed as the server through [interceptor], since OkHttp never asks its `Dns` for an IP literal. Before SDK 37
 * the permission does not exist, and an app that holds INTERNET reaches the local network unasked.
 */
object LocalNetworkGate {
    /** Android 17's API level, the first that withholds the local network. */
    private const val ANDROID_17 = 37

    private lateinit var app: Context

    /** Called once by the process ([me.raddatz.veyq.mobile.android.VeyqApplication]) before any client is made. */
    fun install(context: Context) {
        app = context.applicationContext
    }

    /** Whether the app may reach the local network now: always before Android 17, else once the person allowed it. */
    fun allowed(context: Context = app): Boolean =
        Build.VERSION.SDK_INT < ANDROID_17 ||
            context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** The permission's name: `Manifest.permission.ACCESS_LOCAL_NETWORK`, which compileSdk 37 has. */
    const val PERMISSION = android.Manifest.permission.ACCESS_LOCAL_NETWORK

    /** [inner] (the debug build's resolver, else the system's), keeping only what the app may reach. */
    fun dns(inner: Dns): Dns = Dns { host ->
        if (allowed()) inner.lookup(host)
        else {
            // a .local name is refused before it is resolved: its mDNS lookup is the local network's too
            if (LocalNetwork.isLocalName(host)) throw withheld(LocalNetwork.Withheld(host))
            try {
                LocalNetwork.reachable(host, inner.lookup(host)) { it.address }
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
                LocalNetwork.reachable(host, listOf(InetAddress.getByName(host))) { it.address }
            } catch (e: LocalNetwork.Withheld) {
                throw withheld(e)
            }
        }
        chain.proceed(chain.request())
    }

    /** OkHttp's host of an IP literal: dotted IPv4, or IPv6 without its brackets. */
    private fun isLiteral(host: String): Boolean = ':' in host || IPV4.matches(host)

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /** An asynchronous call's interceptor and resolver must throw an IOException: the core finds [cause] through it. */
    private fun withheld(cause: LocalNetwork.Withheld): IOException = IOException(cause.message, cause)
}
