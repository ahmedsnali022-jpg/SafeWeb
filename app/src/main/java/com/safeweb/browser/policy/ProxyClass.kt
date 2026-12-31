package com.safeweb.browser.policy

/**
 * The proxy classes, as classes rather than as domains on a list.
 *
 * A page the browser can reach must either be the site itself or a page whose content
 * the browser itself fetched. Everything here breaks that: the content is fetched by
 * somebody else's server and handed over as if it were that server's own page, so the
 * allowlist never sees the real destination.
 *
 *  - TRANSLATOR: translate.goog and the translate front ends fetch the target page and
 *    re-serve it. Stopped by: host class, always blocked, no countdown.
 *  - CACHE: webcache, Wayback playback, archive.today and the memento aggregators serve
 *    a stored copy of an arbitrary page. Stopped by: host class for the cache-only hosts,
 *    path rule for web.archive.org (its own UI still opens; a playback does not).
 *  - IPFS: gateways serve arbitrary content addressed by hash, so no hostname carries the
 *    meaning. Stopped by: /ipfs/ and /ipns/ paths on any host, and the `<cid>.ipfs.`
 *    subdomain gateways.
 *  - URL_BOX: a page with its own address bar whose form posts the target URL, and the
 *    server fetches it. Stopped by: a navigation, on a host that is not on the allowlist,
 *    whose URL carries an absolute URL for a host that is not allowed either; the target
 *    cannot be reached, so the box is useless. An allowlisted carrier is never classed
 *    this way, because that is the shape of a search result link or a login return.
 *  - EMBEDDED_BROWSER: a page that draws a mini browser in an iframe. Stopped by the
 *    frame rule in PolicyGate (every iframe/document request is checked as a navigation),
 *    and by URL_BOX when the iframe is fed by a server-side fetch.
 *
 * What this cannot catch, and the report says so: a proxy whose target is hidden in an
 * opaque token (base64, an id, a POST body) or fetched by a page served from an
 * allowlisted host with no URL in the address. That is what the hard-block list of known
 * proxy domains is still for.
 */
object ProxyClass {

    enum class Kind { TRANSLATOR, CACHE, IPFS, URL_BOX, PROXY_APP }

    data class Hit(val kind: Kind, val detail: String)

    private val TRANSLATOR_HOSTS = setOf(
        "translate.googleusercontent.com",
        "translate.yandex.com",
        "translate.yandex.ru",
        "translatetheweb.com",
    )

    private val CACHE_HOSTS = setOf(
        "r.jina.ai",
        "api.codetabs.com",
        "thingproxy.freeboard.io",
        "cors.isomorphic-git.org",
        "api.scrapingant.com",
        "api.scraperapi.com",
        "webcache.googleusercontent.com",
        "cache.google.com",
        "cc.bingj.com",
        "cachedview.nl",
        "cachedview.com",
        "cachedpages.com",
        "timetravel.mementoweb.org",
        "archive.ph",
        "archive.today",
        "archive.is",
        "archive.li",
        "archive.md",
        "archive.vn",
        // Readers that fetch the page themselves and hand back their own copy of it, the same
        // job as a cache: 12ft.io lifts a page past a paywall, textise re-renders it as text.
        "12ft.io",
        "textise.net",
        "textise.dotdash.com",
    )

    /** Query parameters that commonly carry "fetch this URL for me". */
    private val PROXY_PARAMS = setOf(
        // Deliberately no "q": it is the commonest generic query parameter, and a search
        // page carrying a URL in q is a search, not a proxy.
        "url", "u", "uri", "link", "goto", "go", "dest", "destination", "target",
        "proxy", "fetch", "load", "open", "view", "page", "site", "href", "src", "ref",
        "addr", "address", "web", "remote", "visit", "browse",
    )

    /**
     * The paths a proxy front end serves, whatever domain it sits on. These fronts rotate a
     * new free host and a new random subdomain every week, so the address is the least
     * durable thing about them; the request path is the same everywhere.
     *
     * The filenames are unambiguous. The four prefixes are broader: /bare/, /wisp/,
     * /service/gateway and /~/sj/ could in principle appear on an ordinary site, and they are
     * accepted here because a page that serves them is either a proxy or is asking for
     * something a proxy serves. If one of them ever closes a real site, the path is the thing
     * to remove, not the rule.
     */
    private val PROXY_PATHS = listOf(
        "/uv/uv.config.js", "/uv/uv.sw.js", "/uv/uv.bundle.js", "/uv/uv.handler.js",
        "/uv/uv.client.js", "/uv.config.js", "/uv.sw.js", "/uv.bundle.js",
        "/scramjet/controller.sw.js", "/scramjet.js", "/scramjet.wasm", "/scramjet.all.js",
        "/controller.inject.js",
        "/rammerhead.js", "/hammerhead.js", "/worker-hammerhead.js", "/transport-worker.js",
        "/service/gateway",
        "/controller/controller.api.js",
        "/assets/js/proxy.js",
    )

    private val PROXY_PREFIXES = listOf(
        "/bare/v1/", "/bare/v2/", "/bare/v3/", "/~/sj/", "/wisp/",
        // From the 2026-12-14 school-proxy sweep: the asset directories the front ends
        // ask for, which no ordinary site has a reason to request.
        "/uv/", "/scram/", "/scramjet/", "/baremux/",
    )

    /**
     * The bare-server transport, named by its own headers.
     *
     * The path rule above only sees a bare server that kept its stock address
     * (`/bare/v1/` and friends). Moving the endpoint to any other path is a one-line
     * config change, and then nothing in the address says what the request is. The
     * protocol itself cannot move as easily: a bare request carries the real
     * destination in `x-bare-host`, `x-bare-protocol` and `x-bare-path`, with
     * `x-bare-port`, `x-bare-headers` and `x-bare-forward-headers` beside them, and
     * the client that speaks it (bare-mux's bare transport, Ultraviolet's stock
     * transport) sends those names whatever path it was pointed at.
     *
     * Any `x-bare-` request header is the signature, not one name in particular: no
     * ordinary site invents that prefix, and requiring a pair would let a client that
     * trims the optional headers through. Header names are case-insensitive, so the
     * comparison is too.
     */
    fun headerHit(headers: Map<String, String>?): Hit? {
        if (headers.isNullOrEmpty()) return null
        for (name in headers.keys) {
            if (name.trim().lowercase().startsWith("x-bare-")) {
                return Hit(Kind.PROXY_APP, "a bare-server transport")
            }
        }
        return null
    }

    /** A request path that only a proxy front end asks for. */
    fun pathHit(path: String): Hit? {
        val p = path.lowercase()
        if (p.isEmpty()) return null
        for (exact in PROXY_PATHS) {
            if (p == exact || p.endsWith(exact)) return Hit(Kind.PROXY_APP, "a proxy front end")
        }
        for (prefix in PROXY_PREFIXES) {
            if (p.startsWith(prefix) || p.contains(prefix)) return Hit(Kind.PROXY_APP, "a proxy front end")
        }
        return null
    }

    fun classify(url: String, isAllowed: (String) -> Boolean): Hit? {
        val uri = parse(url) ?: return null
        val host = uri.host
        val path = uri.path

        if (path.startsWith("/ipfs/") || path.startsWith("/ipns/")) {
            return Hit(Kind.IPFS, "an IPFS gateway path")
        }
        if (host.contains(".ipfs.") || host.contains(".ipns.")) {
            return Hit(Kind.IPFS, "an IPFS gateway subdomain")
        }

        // The path first: it is what survives a change of domain.
        pathHit(path)?.let { return it }

        if (host.endsWith(".translate.goog")) {
            return Hit(Kind.TRANSLATOR, "a translated copy of another site")
        }
        if (host in TRANSLATOR_HOSTS) {
            return Hit(Kind.TRANSLATOR, "a translator that fetches the page for you")
        }
        // translate.google.com is two things on one host: a text tool on its front page, and a
        // proxy on the form that takes an address in u= and hands back Google's copy of that
        // page. Only the second one is closed, so the translator stays usable as a tool.
        if (host == "translate.google.com") {
            val target = uri.param("u") ?: ""
            if (target.startsWith("http://", true) || target.startsWith("https://", true)) {
                return Hit(Kind.TRANSLATOR, "a translated copy of another site")
            }
        }

        if (inCacheHosts(host)) {
            return Hit(Kind.CACHE, "a cache or archive that serves stored copies of pages")
        }
        if ((host == "web.archive.org" || host == "archive.org") && path.startsWith("/web/")) {
            return Hit(Kind.CACHE, "a Wayback playback of another page")
        }

        // A URL in the address that points somewhere not allowed: this is a URL box.
        //
        // Only a host nobody vetted can be one. An allowlisted host that carries another
        // address is a search engine, a result redirector or a login that names where it
        // returns to, and the destination is checked when it is navigated to, so closing
        // the carrier would close Google's own links and every sign-in that names a
        // return address.
        // This used to be skipped when the carrier host was allowed, on the reasoning that an
        // allowlisted host carrying an address is a search engine or a sign-in return URL. That
        // was wrong in the one way that matters: a trusted host is not a trusted URL, and an
        // allowed domain hosting a proxy could carry any address past the gate. The cases that
        // reasoning protected are handled inside embeddedTarget, which does not read a search
        // host's query or a known redirector as a URL box.
        val target = embeddedTarget(uri, host)
        if (target != null && !isAllowed(target)) {
            return Hit(Kind.URL_BOX, "a link that asks a server to fetch $target")
        }
        return null
    }

    /**
     * A reader or archive host, or any subdomain of one. Matched by walking the parent suffixes
     * like every table does, because an exact comparison let `www.textise.net` walk past the
     * entry for `textise.net` and open as an ordinary allowlisted site.
     */
    private fun inCacheHosts(host: String): Boolean {
        var h = host.lowercase().trimEnd('.')
        while (true) {
            if (h in CACHE_HOSTS) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }

    /** Hosts whose job includes redirecting to somewhere else; the redirect gets checked. */
    private val REDIRECTOR_HOSTS = setOf("youtube.com", "youtu.be", "googleusercontent.com")

    private fun embeddedTarget(uri: Parsed, host: String): String? {
        // A search engine carries the query, and its result links, in the URL; it is not
        // fetching the page itself. The destination is checked when it is navigated to.
        if (SafeSearch.isSearchHost(host)) return null
        if (host in REDIRECTOR_HOSTS || REDIRECTOR_HOSTS.any { host.endsWith(".$it") }) return null

        val path = uri.path
        if (path.contains("://")) {
            hostOf(path.substringAfter("://"))?.let { if (it != host) return it }
        }

        for (pair in uri.rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val name = pair.substringBefore("=").lowercase()
            if (name !in PROXY_PARAMS) continue
            val value = uri.param(name) ?: continue
            val candidate = when {
                value.startsWith("http://", true) || value.startsWith("https://", true) -> value
                value.startsWith("//") -> "https:$value"
                else -> continue
            }
            val targetHost = parse(candidate)?.host ?: continue
            if (targetHost != host && targetHost.isNotEmpty()) return targetHost
        }
        return null
    }

    private fun hostOf(rest: String): String? {
        val trimmed = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (trimmed.isEmpty()) return null
        return trimmed.substringBefore(':').lowercase().takeIf { it.contains('.') }
    }
}
