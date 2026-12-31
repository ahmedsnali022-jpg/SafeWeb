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
    private val onSpeculate: (String, String, Boolean, String) -> Unit = { _, _, _, _ -> },
    private val onAllowImages: () -> Unit = {},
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

    /**
     * A link the user's finger or pointer is on. This only reports the address; whether
     * anything is warmed or fetched is decided natively, through the policy gate, the
     * user's switches and a rate cap — a page calling this in a loop gains nothing.
     */
    @JavascriptInterface
    fun speculate(url: String?, rel: String?, download: Boolean, target: String?) {
        val href = url ?: return
        if (href.length > 4096) return
        try {
            onSpeculate(href, rel.orEmpty(), download, target.orEmpty())
        } catch (e: Exception) {
            // Speculation is an optimisation; it must never take the page down.
        }
    }

    /** The user tapped a data-saver-deferred picture and wants that one loaded. */
    @JavascriptInterface
    fun allowImages() {
        try {
            onAllowImages()
        } catch (e: Exception) {
            // As above: never worth a crash.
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
