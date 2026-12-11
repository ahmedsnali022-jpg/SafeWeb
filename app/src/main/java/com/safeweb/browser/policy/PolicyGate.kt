package com.safeweb.browser.policy

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream

/**
 * The single decision point in front of the WebView.
 *
 * Every http(s) request the WebView makes passes through [intercept]:
 *  - a hard-blocked host is refused whatever it is (page, iframe, image, script, fetch),
 *  - a proxy-class navigation (translator, cache, IPFS, URL box) is refused with no way
 *    past the block page,
 *  - a search that switches SafeSearch off is replaced by the same search with it on,
 *  - a non-hard-blocked subresource is let through, so pages that pull scripts and fonts
 *    from CDNs keep working,
 *  - a navigation (main frame, or an iframe/document request) needs an allowlist hit, an
 *    essentials hit, or an unexpired pass, otherwise it gets the block page.
 *
 * The block page is returned as the response body for the blocked URL, so the address
 * bar keeps showing what was blocked and every reload is checked again. That is what
 * closes upstream's "second visit to the same host loads" hole.
 */
class PolicyGate(context: Context) {

    private val appContext = context.applicationContext
    private val lock = LockState.get(appContext)

    sealed class Command {
        object Back : Command()
        class Unlock(val kind: Kind, val host: String, val url: String) : Command() {
            enum class Kind { PASSWORD, COUNTDOWN, CANCEL, ALLOW, BLOCK }
        }
    }

    fun lock(): LockState = lock

    fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val uri = request.url
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty()) return null

        val navigation = isNavigation(request)

        when (val state = DomainPolicy.state(appContext)) {
            is DomainPolicy.PolicyState.Failed -> return htmlResponse(
                BlockPage.html(
                    host = host,
                    url = uri.toString(),
                    reason = NavBlockReason.NOT_LISTED,
                    countdownMs = 0,
                    hasPassword = false,
                    countdownMinutes = 0,
                    tampered = lock.tampered(),
                    policyError = state.reason,
                )
            )
            is DomainPolicy.PolicyState.Ready -> {
                val policy = state.policy

                if (policy.hardBlocked(host)) {
                    return if (navigation) htmlResponse(page(host, uri, NavBlockReason.HARD_BLOCKED))
                    else emptyForbidden()
                }

                // A site he blocked for good does not load inside other pages either.
                if (!navigation && lock.isPermanentlyBlocked(host)) return emptyForbidden()

                // SafeSearch: a link that turns it off gets the same search with it on.
                val offValue = SafeSearch.disablingValue(uri.toString())
                if (offValue != null) {
                    return htmlResponse(BlockPage.safeSearchPage(SafeSearch.enforce(uri.toString())))
                }

                // Subresources pass unless the block table or the adult name rule says no.
                if (!navigation) {
                    val userAllowed = lock.isAllowed(host)
                    return if (policy.decide(host, false, userAllowed) == Decision.BLOCK) emptyForbidden() else null
                }

                val proxy = ProxyClass.classify(uri.toString()) { target ->
                    policy.navigationDecision(target) == NavBlockReason.NONE
                }
                if (proxy != null) {
                    return htmlResponse(page(host, uri, NavBlockReason.PROXY, proxy.detail))
                }

                if (lock.hasPass(host)) return null
                // A site he allowed from the decision list opens without asking again.
                if (lock.isAllowed(host)) return null
                var reason = policy.navigationDecision(host, lock.isAllowed(host))
                // A site the user blocked for good is final, whatever the allowlist says.
                if (reason != NavBlockReason.NONE && lock.isPermanentlyBlocked(host)) {
                    return if (navigation) htmlResponse(page(host, uri, NavBlockReason.HARD_BLOCKED))
                    else emptyForbidden()
                }
                if (reason == NavBlockReason.NONE) return null
                // Neither list: he decides before anything loads, and the answer is kept.
                if (reason == NavBlockReason.NOT_LISTED || reason == NavBlockReason.ADULT_SUSPECT) {
                    return htmlResponse(page(host, uri, reason, decision = true))
                }
                return htmlResponse(page(host, uri, reason))
            }
            else -> return htmlResponse(
                BlockPage.html(
                    host = host,
                    url = uri.toString(),
                    reason = NavBlockReason.NOT_LISTED,
                    countdownMs = 0,
                    hasPassword = false,
                    countdownMinutes = 0,
                    tampered = lock.tampered(),
                    policyError = "block list still loading",
                )
            )
        }
    }

    private fun page(
        host: String,
        uri: Uri,
        reason: NavBlockReason,
        detail: String? = null,
        decision: Boolean = false,
    ): String = BlockPage.html(
        host = host,
        url = uri.toString(),
        reason = reason,
        countdownMs = lock.countdownRemaining(host),
        hasPassword = lock.hasPassword(),
        countdownMinutes = lock.countdownMinutes(),
        tampered = lock.tampered(),
        detail = detail,
        decision = decision,
    )

    /**
     * Backstop for a main-frame navigation that reached the WebView without passing
     * through [intercept]: the block page for a hard-blocked host, or null when the page
     * may load. Only the hard block is repeated here, so the decision page and the
     * countdown keep their single path.
     */
    fun hardBlockPage(url: String): String? {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty()) return null
        val state = DomainPolicy.state(appContext)
        if (state !is DomainPolicy.PolicyState.Ready) return null
        if (!state.policy.hardBlocked(host)) return null
        return page(host, uri, NavBlockReason.HARD_BLOCKED)
    }

    /** safeweb:// links from the block page. Returns null for anything else. */
    fun parseCommand(raw: String?): Command? {
        if (raw == null || !raw.startsWith("safeweb://", ignoreCase = true)) return null
        val uri = Uri.parse(raw)
        val path = uri.host?.lowercase() ?: return null
        if (path == "back") return Command.Back
        if (path != "unlock") return null
        val kind = when (uri.getQueryParameter("cmd")?.lowercase()) {
            "password" -> Command.Unlock.Kind.PASSWORD
            "countdown" -> Command.Unlock.Kind.COUNTDOWN
            "cancel" -> Command.Unlock.Kind.CANCEL
            "allow" -> Command.Unlock.Kind.ALLOW
            "block" -> Command.Unlock.Kind.BLOCK
            else -> return null
        }
        val host = uri.getQueryParameter("host")?.lowercase()?.trimEnd('.') ?: return null
        val url = uri.getQueryParameter("u") ?: return null
        return Command.Unlock(kind, host, url)
    }

    private fun isNavigation(request: WebResourceRequest): Boolean {
        if (request.isForMainFrame) return true
        val headers = request.requestHeaders ?: return false
        for ((name, value) in headers) {
            if (name.equals("Sec-Fetch-Dest", ignoreCase = true)) {
                return when (value.lowercase()) {
                    "document", "iframe", "frame" -> true
                    else -> false
                }
            }
        }
        return false
    }

    private fun htmlResponse(html: String) = WebResourceResponse(
        "text/html",
        "utf-8",
        200,
        "OK",
        mapOf("Cache-Control" to "no-store", "Pragma" to "no-cache"),
        ByteArrayInputStream(html.toByteArray(Charsets.UTF_8)),
    )

    private fun emptyForbidden() = WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Forbidden",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(ByteArray(0)),
    )
}
