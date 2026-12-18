package com.safeweb.browser.policy

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewFeature

/**
 * The gate on the one path that does not go through the WebView client.
 *
 * A service worker fetches on its own, from its own thread, and those requests never reach
 * `SmartCookieWebViewClient.shouldInterceptRequest`. That made it the only door in the browser
 * that never asked the tables: a page on an allowed site could register a worker, have it fetch
 * a blocked host, and serve the answer back to the page — and the same worker keeps serving it
 * from its cache after the host is blocked, which is worse because nothing on the wire says so.
 *
 * The same gate answers here, with no page host: a worker request is a subresource by nature,
 * so the rule is the one subresources already get — hard-blocked hosts refused outright, code
 * from a host nobody vetted refused unless it is on the allowlist, and everything a page is
 * allowed to show still loads.
 */
object ServiceWorkerGate {

    @Volatile
    private var installed = false

    /** Idempotent, and safe to call before the tables have finished loading. */
    fun install(context: Context) {
        if (installed) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)) {
            return
        }
        val gate = PolicyGate(context.applicationContext)
        val ok = runCatching {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                object : ServiceWorkerClientCompat() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                        gate.intercept(request, null)
                }
            )
        }.isSuccess
        installed = ok
    }
}
