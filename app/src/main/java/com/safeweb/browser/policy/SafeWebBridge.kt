package com.safeweb.browser.policy

import android.webkit.JavascriptInterface

/**
 * The one thing a page is allowed to ask the app: "may this host be reached?", and "look
 * at me again".
 *
 * It answers only those two questions. It cannot unlock, allow, navigate or read the lock
 * state, so a hostile page that finds the object gains a policy oracle and nothing else.
 * That is a deliberate trade: a page can already learn which hosts the browser refuses by
 * loading them, and in exchange the websocket, worker and service-worker guards can ask
 * the same table the HTTP gate uses instead of carrying a second copy of the policy.
 */
class SafeWebBridge(
    private val isHostAllowed: (String) -> Boolean,
    private val onRecheck: () -> Unit,
) {

    @JavascriptInterface
    fun allowed(host: String?): Boolean {
        val key = host?.lowercase()?.trimEnd('.') ?: return false
        if (key.isEmpty()) return false
        return try {
            isHostAllowed(key)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * A request path that only a proxy front end asks for. The tunnel a proxy keeps open is a
     * socket on its own allowed host, so the host check above cannot see it; the path is the
     * one part of it that a rename does not touch.
     */
    @JavascriptInterface
    fun blockedPath(path: String?): Boolean {
        val p = path ?: return false
        return try {
            ProxyClass.pathHit(p) != null
        } catch (e: Exception) {
            false
        }
    }

    @JavascriptInterface
    fun recheck() {
        try {
            onRecheck()
        } catch (e: Exception) {
            // A page asking to be looked at again is never worth a crash.
        }
    }
}
