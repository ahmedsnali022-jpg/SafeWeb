package com.safeweb.browser.policy

import java.net.URLDecoder

/**
 * The shape of a proxy in the address itself.
 *
 * Built from the signature research, in the order that matters: the rules with the highest
 * coverage and the lowest false-positive cost first. Only shapes the research verified are
 * here. Rows it marked as recall are not shipped as signatures.
 *
 * What is deliberately not here, because each one costs real sites:
 *  - a bare `/session`, `/main/` or `/gateway` in a path. All three are ordinary on real
 *    sites. `/gateway` and `/main/` are only matched when they carry an absolute URL, which
 *    is rule 1, and `/session` is not matched at all.
 *  - `?q=` on its own. It is the most common search parameter on the web, so it counts only
 *    when its value decodes to an absolute http(s) URL.
 *  - history.replaceState on load, data: or blob: iframes on their own, document.domain, and a
 *    service worker at root on its own. Ordinary web plumbing, all four.
 *
 * The transport endpoints (`/bare/v1|v2|v3/`, `/wisp/`) are here because the research expects
 * them to live longest: a proxy that writes its own transport leaves the TompHTTP and Wisp
 * ecosystem entirely, and then no off-the-shelf front end works with its backend. When
 * something gets through, defend this rule first.
 */
object ProxySignatureRule {

    /** The stock asset paths. A prefix alone is never enough: `/uv/` needs its file name. */
    private val ASSETS = listOf(
        "/uv/uv.bundle.js",
        "/uv/uv.config.js",
        "/uv/uv.sw.js",
        "/uv/uv.handler.js",
        "/uv/uv.client.js",
        "/uv/sw.js",
        "/uv/service/",
        "/scramjet/scramjet.js",
        "/scramjet/scramjet.wasm",
        "/scramjet/controller.sw.js",
        "/scramjet.all.js",
        // Rammerhead and hammerhead ship these names in their own bundle; none is a word an
        // ordinary site puts in a path.
        "/hammerhead.js",
        "/worker-hammerhead.js",
        "/transport-worker.js",
        "/controller/controller.inject.js",
        "/controller/controller.api.js",
        "/~/sj/",
        "/rammerhead.js",
    )

    /** Control endpoints, matched at the origin root only. */
    private val CONTROL = listOf(
        "/newsession",
        "/needpassword",
        "/sessionexists",
        "/editsession",
        "/deletesession",
        "/mainport",
        "/garbagecollect",
        "/bare/v1/",
        "/bare/v2/",
        "/bare/v3/",
        "/wisp/",
        // Womginx sets its own cookie from this path.
        "/womginxaddcookie/",
    )

    /** Named parameters that carry a proxied target. Each still has to hold an absolute URL. */
    /**
     * `strurl` is Textise's own name for the page it should fetch and re-render. It is in the
     * same class as the rest: a parameter that carries an absolute address for the server to
     * fetch, so the value still has to be one.
     */
    private val URL_PARAMS = setOf("u", "url", "_proxurl", "quest", "strurl")

    private val SCHEMES = listOf("http://", "https://", "ws://", "wss://")

    /**
     * A Google Translate host that renders a whole site. The text tool on
     * translate.google.com stays: it translates words he types, and it cannot fetch a page.
     * This shape is the form that fetches, one dotted hostname away from any blocked site.
     */
    private fun translateGoog(host: String): Boolean =
        host == "translate.goog" || host.endsWith(".translate.goog")

    /** Which rule named this address, or null. */
    fun hit(rawUrl: String): String? {
        val uri = runCatching { java.net.URI(rawUrl) }.getOrNull() ?: return null
        val host = (uri.host ?: "").lowercase().trimEnd('.')
        if (translateGoog(host)) return "translate-goog"
        val rawPath = uri.rawPath ?: ""
        val path = decode(rawPath).lowercase()

        // The CGIProxy script names. `nph-` is an Apache NPH-script convention almost nothing
        // else uses, and the target sits in the path without a scheme, so the scheme-in-path
        // rule below cannot see this shape at all.
        val scriptPath = rawPath.lowercase()
        if (scriptPath.contains("nph-proxy.cgi") || scriptPath.contains("nph-proxy.pl")) {
            return "proxy-script"
        }

        // 1. A scheme inside a path segment: /https://example.com, /main/https://..., and the
        //    encoded forms of the same thing once they are decoded.
        // Searched in the path as a whole: splitting on '/' cuts "https://" into "https:" and an
        // empty segment, so the split form never saw the shape it was looking for.
        if (SCHEMES.any { path.contains(it) }) return "scheme-in-path"

        // 4. The stock asset paths. These survive a rename of the front end only sometimes,
        //    which is why the global check below exists as well.
        val lowerPath = rawPath.lowercase()
        for (asset in ASSETS) {
            if (lowerPath.contains(asset) || path.contains(asset)) return "stock-asset:$asset"
        }

        // 5 and 6. Control and transport endpoints, at the root.
        for (endpoint in CONTROL) {
            if (path == endpoint || path == endpoint.trimEnd('/') || path.startsWith(endpoint)) {
                return "control-endpoint:$endpoint"
            }
        }

        // 2. A named parameter, or a bare query, holding an absolute URL.
        val rawQuery = uri.rawQuery ?: return null
        if (rawQuery.isEmpty()) return null
        // The whole query is the target, with no name at all: node-unblocker and
        // surrogafier both use this shape. Only counts when it really is an address.
        if (absolute(decode(rawQuery).trim())) return "bare-query-url"
        for (pair in rawQuery.split('&')) {
            val name = decode(pair.substringBefore('=')).trim().lowercase()
            val value = decode(pair.substringAfter('=', "")).trim()
            // PHProxy's own parameter name, and its encrypted mode puts a base64url ciphertext
            // there instead of an address. The name is the signature, so it is read whatever
            // the value looks like.
            if (name == "_proxurl") return "url-param:_proxurl"
            if (!absolute(value)) continue
            if (name.isEmpty()) return "bare-query-url"
            // The named shape. URL_PARAMS was declared and then never consulted, so the whole
            // ?u= / ?url= / ?_proxurl= / ?quest= class was dead and those proxies went unnamed.
            if (name in URL_PARAMS && absolute(value)) return "url-param:$name"
            // `q` is deliberately absent. It is the most common search parameter on the web,
            // and the only row the research carries for it is recall, not verification: a
            // search for a URL would look identical to a legacy PHProxy hit. Searching for an
            // address is ordinary, so this rule does not read that shape at all.
        }
        return null
    }

    private fun absolute(value: String): Boolean {
        val v = value.lowercase()
        return v.startsWith("http://") || v.startsWith("https://")
    }

    /** Decode once, and once more when the value was double-encoded. */
    private fun decode(value: String): String {
        var out = value
        repeat(2) {
            if (!out.contains('%')) return out
            out = runCatching { URLDecoder.decode(out, "UTF-8") }.getOrDefault(out)
        }
        return out
    }
}
