// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.core.net

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.net.Authenticator as JavaAuthenticator
import okhttp3.Authenticator as OkAuthenticator

/** Errors that occur when going through a network proxy, reported separately from errors on the provider's side. */
enum class ProxyFailure {
    /** Couldn't connect to the proxy, or the proxy didn't forward this request. */
    Unreachable,
    /** The proxy requires a user name and password, and the ones given are wrong (or none were given). */
    AuthFailed,
}

/**
 * The network proxy used by Mika's own network connections (model calls, model listing, token exchange for account sign-in, update downloads, built-in browser downloads).
 * [source] gives the proxy address stored at this moment each time (empty string means none); parse results are cached by raw text; call [changed] after the setting changes.
 *
 * - OkHttp clients built via [client] ask [selector] for every request: addresses on this phone or the local network ([LocalHosts.bypassesProxy]) connect directly, others go through the proxy;
 *   with no proxy set or the proxy not applicable ([ProxyAddress.forApp] false), connect directly. Streaming replies are still read piece by piece, without buffering.
 * - The user name and password for an HTTP proxy are sent as `Proxy-Authorization` when the proxy asks for them (and before building a tunnel); if the same request carried them and is still rejected, it is not retried.
 * - The user name and password for a SOCKS proxy can only be given through the single process-wide [java.net.Authenticator]: the one installed by [installSocksAuth]
 *   only answers requests for the current SOCKS proxy (host and port both match), and answers nothing else.
 */
class NetProxy(private val source: () -> String) {
    private class Parsed(val raw: String, val address: ProxyAddress?)

    @Volatile private var parsed: Parsed? = null
    private val pools = CopyOnWriteArrayList<WeakReference<okhttp3.ConnectionPool>>()

    /** The proxy Mika's own connections use at this moment; null when unset, malformed or not applicable. */
    fun current(): ProxyAddress? {
        val raw = runCatching(source).getOrDefault("")
        parsed?.takeIf { it.raw == raw }?.let { return it.address }
        val address = ProxyAddress.parse(raw)?.takeIf { it.forApp }
        parsed = Parsed(raw, address)
        return address
    }

    /** The proxy to use for connecting to this host; addresses on this phone or the local network connect directly (null). */
    fun proxyFor(host: String): ProxyAddress? = current()?.takeUnless { LocalHosts.bypassesProxy(host) }

    val selector: ProxySelector = Selector()

    val authenticator: OkAuthenticator = OkAuthenticator { route, response -> authenticate(route, response) }

    private fun authenticate(route: Route?, response: Response): Request? {
        // Rejected even with the user name and password: don't retry; leave it to the caller to report "The network proxy rejected the user name or password"
        if (response.request.header(PROXY_AUTHORIZATION) != null) return null
        val proxy = current() ?: return null
        if (proxy.socks || !proxy.hasCredentials) return null
        if (route != null && route.proxy.type() != Proxy.Type.HTTP) return null
        return response.request.newBuilder().header(PROXY_AUTHORIZATION, Credentials.basic(proxy.user, proxy.password)).build()
    }

    /** Builds from [builder] a client that uses the proxy settings here; its connection pool drops idle connections when the setting changes. */
    fun client(builder: OkHttpClient.Builder = OkHttpClient.Builder()): OkHttpClient =
        builder.proxySelector(selector).proxyAuthenticator(authenticator).build().also { pools += WeakReference(it.connectionPool) }

    /** The setting changed: parse again, drop all idle connections, and the next request connects with the new setting (requests in progress finish as before). */
    fun changed() {
        parsed = null
        pools.removeAll { it.get() == null }
        pools.forEach { it.get()?.evictAll() }
    }

    /** User name and password for a SOCKS proxy: only answers requests for the current SOCKS proxy. */
    val socksAuthenticator: JavaAuthenticator = object : JavaAuthenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? =
            socksCredentials(requestingProtocol, requestingHost, requestingPort)
    }

    internal fun socksCredentials(protocol: String?, host: String?, port: Int): PasswordAuthentication? {
        val proxy = current() ?: return null
        if (!proxy.socks || !proxy.hasCredentials) return null
        if (protocol?.startsWith("SOCKS", ignoreCase = true) != true) return null
        if (host == null || !host.removeSurrounding("[", "]").equals(proxy.host, ignoreCase = true) || port != proxy.port) return null
        return PasswordAuthentication(proxy.user, proxy.password.toCharArray())
    }

    /** Install [socksAuthenticator] (one per process); call once at app startup. */
    fun installSocksAuth() = JavaAuthenticator.setDefault(socksAuthenticator)

    private inner class Selector : ProxySelector() {
        val owner: NetProxy get() = this@NetProxy

        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host ?: return listOf(Proxy.NO_PROXY)
            return listOf(proxyFor(host)?.javaProxy() ?: Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }

    companion object {
        private const val PROXY_AUTHORIZATION = "Proxy-Authorization"

        /** The instance used in the product: at app startup, [sharedSource] is connected to the stored setting. */
        @Volatile var sharedSource: () -> String = { "" }
        val shared: NetProxy = NetProxy { sharedSource() }

        /** The instance behind a client built via [client]; null for other clients. */
        fun of(http: OkHttpClient): NetProxy? = (http.proxySelector as? Selector)?.owner

        /** Whether this failure is a proxy problem: [http] went through a proxy to connect to [url], and the error was in connecting to or passing through the proxy. */
        fun failure(http: OkHttpClient, url: HttpUrl, e: IOException): ProxyFailure? {
            of(http)?.proxyFor(url.host) ?: return null
            return classify(e)
        }

        /**
         * Classification of network errors when going through a proxy: the proxy rejecting the user name and password is [ProxyFailure.AuthFailed]; failing to connect to the proxy (connection refused, host not found, connect timeout),
         * the proxy failing to build a tunnel, or an error in the SOCKS handshake is [ProxyFailure.Unreachable]; things like a disconnect while reading the reply are not proxy problems (null).
         */
        fun classify(e: IOException): ProxyFailure? {
            val chain = generateSequence(e as Throwable) { it.cause }.take(6).toList()
            val messages = chain.map { it.message.orEmpty() }
            if (messages.any { it.contains("authenticate with proxy", true) || (it.contains("SOCKS", true) && it.contains("auth", true)) }) {
                return ProxyFailure.AuthFailed
            }
            if (messages.any { it.contains("for CONNECT", true) || it.contains("SOCKS", true) }) return ProxyFailure.Unreachable
            val connecting = chain.any {
                it is ConnectException || it is NoRouteToHostException || it is UnknownHostException ||
                    (it is SocketTimeoutException && it.message.orEmpty().contains("connect", true))
            }
            return if (connecting) ProxyFailure.Unreachable else null
        }
    }
}
