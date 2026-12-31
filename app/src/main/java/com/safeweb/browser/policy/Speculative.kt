package com.safeweb.browser.policy

import android.util.Log
import android.webkit.WebView
import java.lang.reflect.Method

/**
 * A warm connection for the one page he is most likely to continue with.
 *
 * Scope, stated honestly: this file is the handshake itself, and [warmLastSite] warms
 * exactly one origin on its own initiative, the last site he was on. The wider warming —
 * a link under his finger, the top address-bar suggestion, a homepage shortcut — lives
 * in `com.safeweb.browser.speed.Speculation`, which asks the policy gate first and only
 * then calls [preconnectAllowed] here. Prerender is still not anywhere: it renders a
 * page he has not chosen, scripts and all.
 *
 * It never bypasses the policy: the host is put through the same table decision a navigation
 * would get, and a host the policy closes is never warmed. Warming on its own initiative
 * does nothing on a metered connection, because a handshake he did not ask for is still
 * his data; a link he is touching is a different ask, and that decision is Speculation's.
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

    /**
     * Warms [url]'s origin after the caller has already put it through the policy gate
     * and the user's own switches. No metered check here: whether a handshake on this
     * connection is worth it is the caller's decision, made with the intent in hand.
     * Returns false when this WebView has no preconnect API, so the caller can fall
     * back to a `<link rel="preconnect">` instead of reporting a warm-up that never ran.
     */
    fun preconnectAllowed(webView: WebView, url: String): Boolean =
        preconnect(webView, url, metered = false, allowed = true)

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
