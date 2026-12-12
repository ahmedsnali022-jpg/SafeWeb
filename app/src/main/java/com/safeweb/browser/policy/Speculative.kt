package com.safeweb.browser.policy

import android.util.Log
import android.webkit.WebView
import java.lang.reflect.Method

/**
 * A warm connection for the one page he is most likely to continue with.
 *
 * Scope, stated honestly: this is preconnect only, and it warms exactly one origin, the last site
 * he was on. Prefetch and prerender both need a WebView too and both fetch or render a page, so
 * they are not here. On this app the whole speculative item is worth one handshake, and it is
 * worth that much only because it costs nothing.
 *
 * It never bypasses the policy: the host is put through the same table decision a navigation
 * would get, and a host the policy closes is never warmed. It does nothing on a metered
 * connection, because a handshake he did not ask for is still his data.
 *
 * The call is made by reflection on purpose. The preconnect API arrived in a Jetpack WebKit
 * version we do not pin and it is marked experimental, so if the method is missing the check
 * below fails and the browser loads the page exactly as it does today. That is the honest failure
 * mode: no crash, no half-configured network stack, and nothing that looks like a feature it is
 * not.
 */
object Speculative {

    private const val TAG = "Speculative"
    private const val PROFILE_CLASS = "androidx.webkit.Profile"
    private const val WEBVIEW_COMPAT = "androidx.webkit.WebViewCompat"

    @Volatile
    private var resolved = false
    private var getProfile: Method? = null
    private var preconnect: Method? = null

    private fun resolve(): Boolean {
        if (resolved) return preconnect != null
        resolved = true
        runCatching {
            val compat = Class.forName(WEBVIEW_COMPAT)
            getProfile = compat.getMethod("getProfile", WebView::class.java)
            preconnect = Class.forName(PROFILE_CLASS).getMethod("preconnect", String::class.java)
        }.onFailure { Log.d(TAG, "preconnect is not available in this WebKit: ${it.message}") }
        return preconnect != null
    }

    fun available(): Boolean = resolve()

    /** Returns true only when the call was actually made, so a no-op is never reported as success. */
    fun preconnect(webView: WebView, url: String, metered: Boolean, allowed: Boolean): Boolean {
        if (metered || !allowed) return false
        if (!resolve()) return false
        return runCatching {
            val profile = getProfile!!.invoke(null, webView) ?: return false
            preconnect!!.invoke(profile, url)
            true
        }.getOrElse {
            Log.d(TAG, "preconnect failed: ${it.message}")
            false
        }
    }

    /** Warms the last site he was on, if the policy allows it and the connection is not metered. */
    fun warmLastSite(webView: WebView, context: android.content.Context) {
        val host = PageTiming.lastHost(context) ?: return
        val state = DomainPolicy.state(context)
        val policy = (state as? DomainPolicy.PolicyState.Ready)?.policy ?: return
        val lock = LockState.get(context)
        if (lock.isPermanentlyBlocked(host)) return
        if (policy.navigationDecision(host, lock.isAllowed(host)) != NavBlockReason.NONE) return
        val metered = runCatching {
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            val caps = manager?.getNetworkCapabilities(manager.activeNetwork)
            caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        }.getOrDefault(true)
        preconnect(webView, "https://$host/", metered, true)
    }
}
