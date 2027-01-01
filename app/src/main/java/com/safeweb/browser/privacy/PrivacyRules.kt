package com.safeweb.browser.privacy

/**
 * The decisions the privacy features make without a phone in front of them, kept pure so
 * they can be tested on a JVM: which hosts are excepted from third-party cookie blocking,
 * and when a private session's stores must be wiped.
 *
 * Third-party cookies, stated honestly: Android WebView has no partitioned (CHIPS-style)
 * cookie jar an app can switch on. [android.webkit.CookieManager.setAcceptThirdPartyCookies]
 * is per-WebView and all-or-nothing — a third-party cookie is either stored and sent, in
 * the one shared jar, or refused. So SafeWeb blocks by default rather than claiming an
 * isolation WebView cannot give, and the exception below re-allows third-party cookies
 * only while the top-level site is one he named. The exception is judged on the top-level
 * host because that is the only granularity the platform call has: it cannot be scoped to
 * "this embed on that page", and switching it mid-page would race the subresources.
 */
object PrivacyRules {

    /**
     * Normalizes one host as he might type it — with a scheme, a path, a port, a leading
     * `*.` or `www.`, capitals, a trailing dot — to the bare host, or null when what is
     * left is not a host at all. A bare IP is refused: an exception for an address is an
     * exception for whoever holds that address next, and the policy gate refuses bare
     * addresses as pages anyway.
     */
    fun normalizeHost(raw: String?): String? {
        var host = raw?.trim()?.lowercase() ?: return null
        if (host.isEmpty()) return null
        host = host.substringAfter("://", host)
        host = host.substringBefore('/').substringBefore('?').substringBefore('#')
        host = host.substringAfter('@')
        if (host.startsWith("*.")) host = host.substring(2)
        if (host.startsWith("www.")) host = host.substring(4)
        // A port, but not an IPv6 literal: those are refused below either way.
        if (!host.startsWith("[")) host = host.substringBefore(':')
        host = host.trimEnd('.')
        if (host.isEmpty() || host.length > 253) return null
        if (!host.contains('.')) return null
        if (host.all { it.isDigit() || it == '.' }) return null
        val labels = host.split('.')
        if (labels.any { label ->
                label.isEmpty() || label.length > 63 ||
                    label.first() == '-' || label.last() == '-' ||
                    !label.all { it.isLetterOrDigit() || it == '-' }
            }
        ) {
            return null
        }
        // The last label is a TLD, never a number and never one letter.
        val tld = labels.last()
        if (tld.length < 2 || !tld.all { it.isLetter() }) return null
        return host
    }

    /** The exception list as stored: hosts separated by commas, spaces or new lines. */
    fun parseExceptions(raw: String?): List<String> =
        raw.orEmpty()
            .split(',', ';', ' ', '\t', '\n', '\r')
            .mapNotNull(::normalizeHost)
            .distinct()

    /** How the list is written back after an edit, so what he sees is what is enforced. */
    fun formatExceptions(hosts: List<String>): String =
        hosts.mapNotNull(::normalizeHost).distinct().joinToString(", ")

    /**
     * Whether [topHost] — the site in the address bar — is on the exception list. An
     * entry covers the host itself and its subdomains, because a sign-in that bounces
     * between `example.com` and `accounts.example.com` is one site to him; it never
     * covers a lookalike (`notexample.com`) or a host that merely ends with the entry
     * as a subdomain of somebody else's (`example.com.evil.com`).
     */
    fun isExcepted(topHost: String?, exceptions: List<String>): Boolean {
        val host = normalizeHost(topHost) ?: return false
        return exceptions.any { entry ->
            val exception = normalizeHost(entry) ?: return@any false
            host == exception || host.endsWith(".$exception")
        }
    }

    /**
     * The one answer handed to `CookieManager.setAcceptThirdPartyCookies`: third-party
     * cookies are accepted only when blocking is off, or while the top-level site is
     * excepted. First-party cookies are not decided here at all — the existing cookies
     * switch owns those, in private tabs as in normal ones.
     */
    fun acceptThirdPartyCookies(
        blockEnabled: Boolean,
        topHost: String?,
        exceptions: List<String>,
    ): Boolean = !blockEnabled || isExcepted(topHost, exceptions)

    /**
     * Whether closing a tab ends the private session and its stores must be wiped: the
     * tab being closed is private and no other private tab remains. Closing one of
     * several private tabs wipes only that tab's own history and form data (the caller
     * does that); the shared cookie/cache/DOM stores belong to the session, and wiping
     * them under a still-open private tab would sign him out of the tab he kept.
     */
    fun shouldWipePrivateSession(closingTabIsPrivate: Boolean, remainingPrivateTabs: Int): Boolean =
        closingTabIsPrivate && remainingPrivateTabs <= 0
}
