// Modified by the Jonghakseo/Mika-Kor fork (Korean localization); see docs/ko-fork/CHANGES.md.
package com.wangzan101.mika.cap.web

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import com.wangzan101.mika.core.net.LocalHosts
import com.wangzan101.mika.core.net.NetProxy
import com.wangzan101.mika.core.net.ProxyAddress

/**
 * Network proxy for the built-in browser (all WebViews in this process), using the same address as Settings > Network proxy.
 * Android WebView can only set a proxy for the App alone when it supports "proxy override" ([ProxyController] from androidx.webkit);
 * when it doesn't, or the proxy is SOCKS with username and password (the browser engine doesn't support SOCKS auth), the browser connects directly, and the settings page says so.
 * Local and local network addresses still connect directly; when an HTTP proxy needs a username and password, [credentialsFor] answers (see `WebTab`).
 */
object WebProxy {
    /** The browser side's situation at this moment. */
    enum class Mode {
        /** No proxy set (or the proxy is only for the container): direct connection. */
        Off,
        /** The browser goes through the proxy. */
        Applied,
        /** This phone's WebView doesn't support a separate proxy: direct connection. */
        Unsupported,
        /** The browser can't use a SOCKS proxy with username and password: direct connection. */
        SocksWithCredentials,
    }

    private const val TAG = "MikaWebProxy"
    @Volatile private var overridden = false

    /** Decides how the browser connects based on the current settings (pure function, for easy testing). */
    fun mode(address: ProxyAddress?, supported: Boolean): Mode = when {
        address == null -> Mode.Off
        !supported -> Mode.Unsupported
        address.socks && address.hasCredentials -> Mode.SocksWithCredentials
        else -> Mode.Applied
    }

    /** Proxy rule syntax the browser engine accepts. Some engines only accept `socks://` for SOCKS; try `socks5://` first. */
    fun rules(address: ProxyAddress): List<String> {
        val host = if (address.host.contains(':')) "[${address.host}]" else address.host
        return if (address.socks) listOf("socks5://$host:${address.port}", "socks://$host:${address.port}")
        else listOf("http://$host:${address.port}")
    }

    /** Whether WebView supports a separate proxy; the query itself loads WebView, so call it on a background thread. */
    fun supported(): Boolean = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) }.getOrDefault(false)

    /** The browser side's situation at this moment (loads WebView, so call it on a background thread). */
    fun mode(): Mode = NetProxy.shared.current().let { mode(it, it != null && supported()) }

    /**
     * Sets (or removes) the proxy on this process's WebViews according to the current settings. Does nothing when no proxy is set and none ever was (WebView isn't loaded for this).
     * Done on the main thread; can be called from any thread.
     */
    fun apply(context: Context) {
        val address = NetProxy.shared.current()
        if (address == null && !overridden) return
        Handler(Looper.getMainLooper()).post {
            runCatching { applyNow(address) }.onFailure { Log.w(TAG, "proxy override failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun applyNow(address: ProxyAddress?) {
        if (!supported()) return
        val controller = ProxyController.getInstance()
        if (mode(address, true) != Mode.Applied || address == null) {
            if (overridden) controller.clearProxyOverride({ it.run() }, {})
            overridden = false
            return
        }
        for (rule in rules(address)) {
            val config = ProxyConfig.Builder().addProxyRule(rule).bypassSimpleHostnames().apply {
                LocalHosts.BYPASS_RULES.forEach { addBypassRule(it) }
            }.build()
            val ok = runCatching { controller.setProxyOverride(config, { it.run() }, {}) }.isSuccess
            if (ok) {
                overridden = true
                return
            }
        }
    }

    /** When the browser asks for a username and password: answer only if it is the current HTTP proxy asking, never for other hosts (a site's own sign-in prompt). */
    fun credentialsFor(host: String?): Pair<String, String>? {
        val p = NetProxy.shared.current() ?: return null
        if (p.socks || !p.hasCredentials || host == null) return null
        if (!host.removeSurrounding("[", "]").equals(p.host, ignoreCase = true)) return null
        return p.user to p.password
    }
}

/** Answers for the proxy at most three times per tab's main document; the count resets on the next navigation, so the tab doesn't need closing after fixing the settings. Used only on the main thread. */
internal class WebProxyAuth {
    private var answers = 0

    fun onPageStarted() { answers = 0 }

    fun credentialsFor(host: String?): Pair<String, String>? {
        val credentials = WebProxy.credentialsFor(host) ?: return null
        if (answers >= 3) return null
        answers++
        return credentials
    }
}
