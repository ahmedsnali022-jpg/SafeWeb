package com.safeweb.browser.policy

import java.util.Locale

/**
 * HTTPS upgrading as pure decisions: which http addresses become https, which hosts are
 * local enough that upgrading them would only break them, and which load failures mean
 * the upgraded address is not there. No Android, so it is unit-tested on its own.
 *
 * The old code did this in onPageStarted with a synchronous HEAD request on the main
 * thread (which throws there, so it quietly never worked) and a string replace of
 * "http://" anywhere in the address. This replaces that: the scheme is rewritten before
 * the navigation starts, and a failure is answered with a question, not a loop.
 */
object HttpsGuard {

    /**
     * The https form of an http address, or null when it should be left alone: already
     * https, not a web address, or a local/intranet host where https is not expected.
     * Only the scheme changes; host, port, path and query are kept as they were, except
     * that an explicit :80 goes, because it is the http port and means nothing over https.
     */
    fun upgrade(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        if (!url.substring(0, schemeEnd).equals("http", ignoreCase = true)) return null
        val rest = url.substring(schemeEnd + 3)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return null
        val host = hostOf(authority) ?: return null
        if (isLocalHost(host)) return null
        val tail = rest.substring(authority.length)
        val newAuthority = if (authority.endsWith(":80")) authority.dropLast(3) else authority
        return "https://$newAuthority$tail"
    }

    /** The http form of an https address, for the explicit fallback the user chooses. */
    fun downgrade(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        if (!url.substring(0, schemeEnd).equals("https", ignoreCase = true)) return null
        return "http://" + url.substring(schemeEnd + 3)
    }

    fun hostOfUrl(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val rest = url.substring(schemeEnd + 3)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        return hostOf(authority)
    }

    private fun hostOf(authority: String): String? {
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']').trim('[', ']')
        } else {
            hostPort.substringBefore(':')
        }.lowercase(Locale.US).trimEnd('.')
        return host.ifEmpty { null }
    }

    /**
     * Localhost, a single-label intranet name, a home-network suffix, or a private /
     * loopback / link-local address. Upgrading these breaks the router page and the
     * printer, and they are not where a stranger can sit in the middle anyway. (A bare
     * public address is refused by the policy gate before any of this is asked.)
     */
    fun isLocalHost(host: String?): Boolean {
        val h = host?.lowercase(Locale.US)?.trimEnd('.') ?: return true
        if (h.isEmpty()) return true
        if (h == "localhost" || h.endsWith(".localhost")) return true
        if (!h.contains('.') && !h.contains(':')) return true
        if (h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home") ||
            h.endsWith(".internal") || h.endsWith(".intranet") || h.endsWith(".onion")
        ) return true
        return isPrivateAddress(h)
    }

    private fun isPrivateAddress(host: String): Boolean {
        if (host.contains(':')) {
            // IPv6: loopback, link-local fe80::/10, unique-local fc00::/7.
            val h = host.lowercase(Locale.US)
            return h == "::1" || h.startsWith("fe8") || h.startsWith("fe9") ||
                h.startsWith("fea") || h.startsWith("feb") ||
                h.startsWith("fc") || h.startsWith("fd")
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        return when (octets[0]) {
            10, 127 -> true
            172 -> octets[1] in 16..31
            192 -> octets[1] == 168
            169 -> octets[1] == 254
            100 -> octets[1] in 64..127
            else -> false
        }
    }

    /**
     * WebViewClient error codes that mean the upgraded https address did not answer, as
     * opposed to the page itself being wrong. Values are the platform constants:
     * ERROR_HOST_LOOKUP -2, ERROR_CONNECT -6, ERROR_IO -7, ERROR_TIMEOUT -8,
     * ERROR_FAILED_SSL_HANDSHAKE -11.
     */
    fun isUpgradeFailure(errorCode: Int): Boolean =
        errorCode == -2 || errorCode == -6 || errorCode == -7 ||
            errorCode == -8 || errorCode == -11
}
