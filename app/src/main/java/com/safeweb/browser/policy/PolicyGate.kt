package com.safeweb.browser.policy

import android.content.Context
import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger

/**
 * The single decision point in front of the WebView.
 *
 * Every http(s) request the WebView makes passes through [intercept]:
 *  - a hard-blocked host is refused whatever it is (page, iframe, image, script, fetch),
 *  - a proxy-class navigation (translator, cache, IPFS, URL box) is refused with no way
 *    past the block page,
 *  - a search that switches SafeSearch off is replaced by the same search with it on,
 *  - a subresource that carries code (script, worker, service worker, fetch, XHR,
 *    websocket) needs an allowlist entry on its own host, while images, fonts, styles and
 *    media load from anywhere, so a page keeps its pictures and its CDN,
 *  - a frame from another site needs an allowlist entry of its own; a frame from the
 *    page's own host is allowed and stays readable,
 *  - a navigation (main frame) needs an allowlist hit, an essentials hit, or a pass,
 *    otherwise it gets the block page.
 *
 * The block page is returned as the response body for the blocked URL, so the address
 * bar keeps showing what was blocked and every reload is checked again. That is what
 * closes upstream's "second visit to the same host loads" hole.
 */
class PolicyGate(context: Context) {

    private val appContext = context.applicationContext
    private val lock = LockState.get(appContext)

    /** His own list, asked first everywhere the shipped hard block is asked. */
    private val userBlocks = UserBlockList.get(appContext)

    /** Subresource refusals on the page being shown, for the count in the address field. */
    private val blockedOnPage = AtomicInteger(0)

    sealed class Command {
        object Back : Command()
        /** Close the notice the page put up, and stay where he is. */
        object Dismiss : Command()
        /** Show the full block page for a URL a notice was about. */
        class Unlock(val kind: Kind, val host: String, val url: String) : Command() {
            enum class Kind { PASSWORD, PASS, REVIEW, CANCEL, ALLOW, BLOCK, WAIT }
        }
    }

    fun lock(): LockState = lock

    /**
     * A host that is loading only so the inspector can judge it. A site on no list is not
     * blocked before it loads any more: it loads behind a cover, the inspector reads it, and
     * either the site stays open or the document is replaced with the block page before it is
     * ever shown. Nothing here is written down, and the entry dies with the navigation.
     */
    private val provisionalHosts = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun beginProvisional(host: String) {
        provisionalHosts[host] = System.currentTimeMillis()
    }

    fun isProvisional(host: String?): Boolean =
        host != null && provisionalHosts.containsKey(host.lowercase().trimEnd('.'))

    fun endProvisional(host: String?) {
        if (host != null) provisionalHosts.remove(host.lowercase().trimEnd('.'))
    }

    fun resetBlockedCount() {
        blockedOnPage.set(0)
    }

    fun blockedCount(): Int = blockedOnPage.get()

    /** Answers the same question the tables answer, for the in-page network guards. */
    fun isHostAllowed(host: String): Boolean {
        val state = DomainPolicy.state(appContext)
        if (state !is DomainPolicy.PolicyState.Ready) return false
        if (userBlocks.blocks(host)) return false
        if (state.policy.hardBlocked(host)) return false
        if (state.policy.nameMatched(host)) return false
        // A host flagged by one adult list only answers yes while a password pass is running:
        // the page he just opened with the password has to be able to load its own parts.
        if (state.policy.isSuspect(host)) return lock.hasPass(host)
        return state.policy.explicitlyAllowed(host, lock.isAllowed(host))
    }

    /**
     * [pageHost] is the host of the document the request is part of, which is what makes
     * "the page's own scripts" and "a frame from somewhere else" different questions.
     */
    fun intercept(request: WebResourceRequest, pageHost: String? = null): WebResourceResponse? {
        val uri = request.url
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty()) return null

        // The block page's own font and styles come from the asset loader's domain. They are
        // ours, they are never a site, and they must load on a page we just blocked.
        if (host == "appassets.androidplatform.net") return null

        val navigation = isNavigation(request)
        val mainFrame = request.isForMainFrame

        when (val state = DomainPolicy.state(appContext)) {
            is DomainPolicy.PolicyState.Failed -> return htmlResponse(
                BlockPage.html(
                    host = host,
                    url = uri.toString(),
                    reason = NavBlockReason.NOT_LISTED,
                    countdownMs = 0,
                    hasPassword = false,
                    tampered = lock.tampered(),
                    policyError = state.reason,
                )
            )
            is DomainPolicy.PolicyState.Ready -> {
                val policy = state.policy

                // A bare-server request names itself in its headers whatever path the
                // endpoint was moved to, so this is asked on every request, page or
                // subresource, and before any allowance: the destination of a bare
                // request is in a header, which means the host in the address is the
                // proxy, never the site being fetched. A pass for that host is not a
                // pass for everywhere the transport can reach.
                if (ProxyClass.headerHit(request.requestHeaders) != null) {
                    if (!navigation) blockedOnPage.incrementAndGet()
                    return if (navigation) htmlResponse(page(host, uri, NavBlockReason.PROXY))
                    else emptyForbidden()
                }

                // His own block comes first, so the allowlist and essentials cannot shadow it.
                if (userBlocks.blocks(host)) {
                    if (!navigation) blockedOnPage.incrementAndGet()
                    return if (navigation) htmlResponse(page(host, uri, NavBlockReason.HARD_BLOCKED))
                    else emptyForbidden()
                }

                if (policy.hardBlocked(host)) {
                    if (!navigation) blockedOnPage.incrementAndGet()
                    return if (navigation) htmlResponse(page(host, uri, NavBlockReason.HARD_BLOCKED))
                    else emptyForbidden()
                }

                // The platform a proxy is built on, refused as a page. It is asked here as well
                // as in navigationVerdict because this path is the one a redirect takes: a page
                // that answers with a 302 to a CDN never passes through the navigation callback,
                // and that is how a proxy on b-cdn.net loaded for him.
                if (ProxyPlatformRule.hit(host) != null) {
                    if (!navigation) blockedOnPage.incrementAndGet()
                    return if (navigation) htmlResponse(page(host, uri, NavBlockReason.PROXY))
                    else emptyForbidden()
                }

                // A brand name in front of a domain that has nothing to do with it, as in
                // google.com.net.rotinwest.com. Asked on the page only, never on an asset.
                if (BrandWordRule.hit(host) != null) {
                    if (!navigation) blockedOnPage.incrementAndGet()
                    return if (navigation) htmlResponse(page(host, uri, NavBlockReason.PROXY))
                    else emptyForbidden()
                }

                // A site he blocked for good does not load inside other pages either.
                if (!navigation && lock.isPermanentlyBlocked(host)) {
                    blockedOnPage.incrementAndGet()
                    return emptyForbidden()
                }

                // SafeSearch: a link that turns it off gets the same search with it on.
                val offValue = SafeSearch.disablingValue(uri.toString())
                if (offValue != null) {
                    return htmlResponse(BlockPage.safeSearchPage(SafeSearch.enforce(uri.toString())))
                }

                val userAllowed = lock.isAllowed(host)

                if (!navigation) {
                    // A proxy front end is closed by what it asks for, not only by where it
                    // lives: the same worker and config files turn up on a new free host and a
                    // new random subdomain every week. This is the one check that survives a
                    // change of domain.
                    if (ProxyClass.pathHit(uri.path ?: "") != null) {
                        blockedOnPage.incrementAndGet()
                        return emptyForbidden()
                    }
                    // The name rule runs on every request, pass or no pass: an address that
                    // says adult content does not load inside a page the password opened.
                    if (policy.nameMatched(host)) {
                        blockedOnPage.incrementAndGet()
                        return emptyForbidden()
                    }
                    // A pass covers the site's own requests: the page the password opened has
                    // to load its pictures, styles and scripts from its own host.
                    if (lock.hasPass(host)) return null
                    // The name rule and the one-list tier apply to every request.
                    if (policy.decide(host, false) == Decision.BLOCK) {
                        blockedOnPage.incrementAndGet()
                        return emptyForbidden()
                    }
                    // Code from a host nobody vetted is what turns an allowed page into a
                    // window on another site. Pictures, fonts, styles and media are not:
                    // they cannot fetch, navigate or run.
                    if (isGatedSubresource(request) &&
                        !policy.explicitlyAllowed(host, userAllowed) &&
                        !sameSite(pageHost, host)
                    ) {
                        blockedOnPage.incrementAndGet()
                        return emptyForbidden()
                    }
                    return null
                }

                // A frame from the page's own host is the same site talking to itself: it
                // is allowed and it stays readable, which is what makes its text visible
                // to the page inspector.
                if (!mainFrame && sameSite(pageHost, host)) return null

                // Any other frame needs an allowlist entry of its own. No decision page
                // and no countdown inside somebody else's box: the frame simply does not
                // load, and the address field counts it.
                if (!mainFrame) {
                    if (!policy.explicitlyAllowed(host, userAllowed)) {
                        blockedOnPage.incrementAndGet()
                        return emptyForbidden()
                    }
                    return null
                }

                val proxy = ProxyClass.classify(uri.toString()) { target ->
                    policy.navigationDecision(target) == NavBlockReason.NONE
                }
                if (proxy != null) {
                    return htmlResponse(page(host, uri, NavBlockReason.PROXY, proxy.detail))
                }

                if (lock.hasPass(host)) return null
                // A site he allowed from the decision list opens without asking again, except
                // a host flagged by one adult list or one whose address names adult content:
                // neither ever opens on a stored allow.
                // A stored allow is no longer a short circuit here: it is passed into the
                // table below, which asks it after shared hosting and the hard classes, so a
                // host he allowed (or the detector allowed) still loses to those.
                val reason = policy.navigationDecision(host, userAllowed)
                // A site the user blocked for good is final, whatever the allowlist says.
                if (reason != NavBlockReason.NONE && lock.isPermanentlyBlocked(host)) {
                    return htmlResponse(page(host, uri, NavBlockReason.HARD_BLOCKED))
                }
                if (reason == NavBlockReason.NONE) return null
                // A site on no list does not open on the first ask: it enters a short wait,
                // and the page says how long is left. Nothing of the site loads meanwhile.
                if (reason == NavBlockReason.NOT_LISTED) {
                    // The countdown he started has run out: the site opens, and it opens for
                    // good, because the wait is a decision he made once, not a pass.
                    if (lock.isWaiting(host) && lock.unlistedWaitRemaining(host) <= 0L) {
                        lock.cancelEntry(host)
                        lock.allowHostOnWaitExpiry(host)
                        return null
                    }
                    // Provisional: the page loads so the inspector can judge what kind of site
                    // it is, behind a cover. A pass keeps it open and remembers it; anything
                    // else replaces the document with this block page before it is shown.
                    beginProvisional(host)
                    return null
                }
                // Flagged by one adult list: the password opens it for one short window and
                // nothing is remembered.
                if (reason == NavBlockReason.ADULT_SUSPECT) {
                    return htmlResponse(page(host, uri, reason))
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
                    tampered = lock.tampered(),
                    policyError = "block list still loading",
                )
            )
        }
    }

    /**
     * The verdict for a main-frame navigation the WebView is about to make, without
     * loading anything: null when the page may load, otherwise the reason it may not.
     * Used to put a notice over the page he is on when he taps a link to a blocked site.
     */
    fun navigationVerdict(url: String): NavBlockReason? {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        if (host.isEmpty()) return null
        val state = DomainPolicy.state(appContext)
        if (state !is DomainPolicy.PolicyState.Ready) return null
        val policy = state.policy
        if (userBlocks.blocks(host)) return NavBlockReason.HARD_BLOCKED
        if (policy.hardBlocked(host)) return NavBlockReason.HARD_BLOCKED
        if (lock.isPermanentlyBlocked(host)) return NavBlockReason.HARD_BLOCKED
        // The platform a proxy is built on, refused as a page. Asked here and nowhere else, so
        // a script or an image a real site loads from the same host is untouched.
        if (ProxyPlatformRule.hit(host) != null) return NavBlockReason.PROXY
        if (BrandWordRule.hit(host) != null) return NavBlockReason.PROXY
        // The proxy signature shapes: a scheme in a path, a stock asset path, a control or
        // transport endpoint, or a named parameter holding an absolute URL. Asked before any
        // allowance, because a proxied page is not the site it claims to be.
        if (ProxySignatureRule.hit(url) != null) return NavBlockReason.PROXY
        val userAllowed = lock.isAllowed(host)
        if (lock.hasPass(host)) return null
        // The carrier's own allowance is deliberately not passed in: a trusted host does not
        // make a trusted URL.
        val proxy = ProxyClass.classify(url) { target ->
            policy.navigationDecision(target) == NavBlockReason.NONE
        }
        if (proxy != null) return NavBlockReason.PROXY
        val reason = policy.navigationDecision(host, userAllowed)
        if (reason == NavBlockReason.NOT_LISTED && NameAdmitRule.hit(host) != null) {
            // A name in the medical or education family does not open the page. It lets the
            // page load behind the cover, where the inspector decides: a clean page is
            // revealed for this session, a framework global or a shell shape closes it before
            // he sees it, and the cover's own timeout closes it if the page never finishes.
            beginProvisional(host)
            return null
        }
        return if (reason == NavBlockReason.NONE) null else reason
    }

    private fun page(
        host: String,
        uri: Uri,
        reason: NavBlockReason,
        detail: String? = null,
    ): String = BlockPage.html(
        host = host,
        url = uri.toString(),
        reason = reason,
        // The countdown belongs to one reason only: a site that is on no list. A class that
        // exists to have no way past it must not be handed a timer by this line.
        countdownMs = if (reason == NavBlockReason.NOT_LISTED) lock.unlistedWaitRemaining(host)
        else lock.countdownRemaining(host),
        waitDays = if (reason == NavBlockReason.NOT_LISTED) lock.countdownDays() else 0,
        hasPassword = lock.hasPassword(),
        tampered = lock.tampered(),
        detail = detail,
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
        if (!state.policy.hardBlocked(host) && !userBlocks.blocks(host)) return null
        return page(host, uri, NavBlockReason.HARD_BLOCKED)
    }

    /** safeweb:// links from the block page. Returns null for anything else. */
    fun parseCommand(raw: String?): Command? {
        if (raw == null || !raw.startsWith("safeweb://", ignoreCase = true)) return null
        val uri = Uri.parse(raw)
        val path = uri.host?.lowercase() ?: return null
        if (path == "back") return Command.Back
        if (path == "dismiss") return Command.Dismiss
        if (path != "unlock") return null
        val kind = when (uri.getQueryParameter("cmd")?.lowercase()) {
            "password" -> Command.Unlock.Kind.PASSWORD
            "pass" -> Command.Unlock.Kind.PASS
            "review" -> Command.Unlock.Kind.REVIEW
            "cancel" -> Command.Unlock.Kind.CANCEL
            "allow" -> Command.Unlock.Kind.ALLOW
            "block" -> Command.Unlock.Kind.BLOCK
            "wait" -> Command.Unlock.Kind.WAIT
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

    /**
     * True for a subresource that can run code or fetch on its own. Those need the host
     * on the allowlist. Pictures, fonts, stylesheets and media are not in the set: a page
     * is allowed to show a picture from anywhere, and blocking them would break half the
     * web for no gain.
     *
     * When the WebView does not say what the request is for, the request is let through
     * as before: guessing "script" for every request would break pages on older WebViews.
     */
    private fun isGatedSubresource(request: WebResourceRequest): Boolean {
        val headers = request.requestHeaders ?: return false
        for ((name, value) in headers) {
            if (!name.equals("Sec-Fetch-Dest", ignoreCase = true)) continue
            return when (value.lowercase()) {
                "script", "worker", "sharedworker", "serviceworker",
                "xslt", "embed", "object", "empty" -> true
                else -> false
            }
        }
        return false
    }

    /** The page's own host, or anything under it. */
    private fun sameSite(pageHost: String?, host: String): Boolean {
        val page = pageHost?.lowercase()?.trimEnd('.') ?: return false
        if (page.isEmpty()) return false
        return host == page || host.endsWith(".$page") || page.endsWith(".$host")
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
