package com.safeweb.browser.speed

import com.cookiegames.smartcookie.preference.IntEnum
import java.net.URI

/**
 * The pure decisions behind preconnect, prefetch, data saver and cache mode.
 *
 * Nothing here touches Android, the network or the policy tables, so every rule can be
 * unit-tested on the JVM. The Android side ([Speculation], [NetworkState]) supplies the
 * facts: what the connection looks like, what the user chose, and — before any of this is
 * asked — whether the policy gate allows the host at all. A `policyAllowed` of false is a
 * hard no here as well as there, so a caller that forgets the gate still cannot warm or
 * fetch a blocked domain through this path.
 */
enum class NetworkKind {
    WIFI,
    MOBILE,
    OTHER_METERED,
    OTHER_UNMETERED,
    OFFLINE,
    UNKNOWN;

    val isUnmetered: Boolean get() = this == WIFI || this == OTHER_UNMETERED
    val isMetered: Boolean get() = this == MOBILE || this == OTHER_METERED
}

/** Off, always on, or on only when the connection costs money (or Android says restrict). */
enum class DataSaverMode(override val value: Int) : IntEnum {
    OFF(0),
    ON(1),
    AUTO(2),
}

enum class SpeculationDecision { NONE, PRECONNECT, PREFETCH }

/** What the page said about the link, beyond its address. */
data class LinkHints(
    val rel: String? = null,
    val download: Boolean = false,
    val target: String? = null,
)

object SpeedPolicy {

    // WebSettings cache-mode values, spelled out so this file stays Android-free.
    const val CACHE_LOAD_DEFAULT = -1
    const val CACHE_LOAD_CACHE_ELSE_NETWORK = 1
    const val CACHE_LOAD_NO_CACHE = 2

    /** Above this the HTTP cache is cleared once, at startup, instead of growing forever. */
    const val CACHE_CAP_BYTES = 512L * 1024 * 1024
    const val CACHE_TRIM_MIN_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

    fun dataSaverActive(
        mode: DataSaverMode,
        network: NetworkKind,
        systemRestricted: Boolean,
        legacySaveDataHeader: Boolean = false,
    ): Boolean = when (mode) {
        DataSaverMode.ON -> true
        DataSaverMode.AUTO -> network.isMetered || systemRestricted
        // The old "Request Save-Data" switch predates this mode; a stored "on" from an
        // older install still means he asked for it, so it is honoured until he picks a
        // mode himself (the picker writes the legacy flag to match).
        DataSaverMode.OFF -> legacySaveDataHeader
    }

    /**
     * Whether a link the user is about to use may be warmed, and how far.
     *
     * Preconnect is a DNS/TLS handshake only: cheap, no page fetched, nothing rendered.
     * Prefetch downloads the document into the HTTP cache, so it is fenced much tighter:
     * Wi-Fi (or another unmetered link) only, data saver off, HTTPS only, and the same
     * host as the page he is on — a cross-origin document fetch with his cookies is not
     * something a hover should cause. Anything that looks like an action rather than a
     * page (login, logout, checkout, a download, a POST-shaped path) gets neither.
     */
    fun decide(
        url: String?,
        currentUrl: String?,
        hints: LinkHints = LinkHints(),
        network: NetworkKind,
        dataSaverActive: Boolean,
        preconnectEnabled: Boolean,
        prefetchEnabled: Boolean,
        policyAllowed: Boolean,
    ): SpeculationDecision {
        if (!policyAllowed) return SpeculationDecision.NONE
        if (dataSaverActive) return SpeculationDecision.NONE
        if (network == NetworkKind.OFFLINE || network == NetworkKind.UNKNOWN) {
            return SpeculationDecision.NONE
        }
        if (!preconnectEnabled && !prefetchEnabled) return SpeculationDecision.NONE
        if (hints.download) return SpeculationDecision.NONE
        val relTokens = hints.rel?.lowercase()?.split(Regex("\\s+"))?.toSet().orEmpty()
        // The site said do not follow this link; speculative following is still following.
        if ("nofollow" in relTokens) return SpeculationDecision.NONE

        val uri = parseHttp(url) ?: return SpeculationDecision.NONE
        val host = uri.host.lowercase().trimEnd('.')
        if (!isPublicHost(host)) return SpeculationDecision.NONE
        if (isActionLike(uri)) return SpeculationDecision.NONE
        if (sameDocument(uri, currentUrl)) return SpeculationDecision.NONE

        val current = parseHttp(currentUrl)
        val sameHost = current != null &&
            current.host.lowercase().trimEnd('.') == host &&
            current.scheme.lowercase() == "https"
        if (prefetchEnabled &&
            network.isUnmetered &&
            uri.scheme.lowercase() == "https" &&
            sameHost
        ) {
            return SpeculationDecision.PREFETCH
        }
        return if (preconnectEnabled) SpeculationDecision.PRECONNECT else SpeculationDecision.NONE
    }

    /**
     * Cache mode for a tab. Online, the server's own Cache-Control decides
     * (LOAD_DEFAULT): images and fonts with sane headers are reused, pages that say
     * no-store are not second-guessed. Offline, a stale copy beats an error page.
     * Incognito never writes a disk cache, whatever the network does.
     */
    fun cacheMode(incognito: Boolean, network: NetworkKind): Int = when {
        incognito -> CACHE_LOAD_NO_CACHE
        network == NetworkKind.OFFLINE -> CACHE_LOAD_CACHE_ELSE_NETWORK
        else -> CACHE_LOAD_DEFAULT
    }

    fun isFontUrl(url: String?): Boolean =
        extensionOf(url) in setOf("woff2", "woff", "ttf", "otf", "eot")

    fun isImageUrl(url: String?): Boolean =
        extensionOf(url) in setOf("png", "jpg", "jpeg", "gif", "webp", "avif", "svg", "bmp", "ico")

    fun shouldTrimCache(sizeBytes: Long, lastTrimMs: Long, nowMs: Long): Boolean =
        sizeBytes > CACHE_CAP_BYTES && nowMs - lastTrimMs >= CACHE_TRIM_MIN_INTERVAL_MS

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024L * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
        else -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
    }

    private fun parseHttp(url: String?): URI? {
        if (url.isNullOrBlank() || url.length > 4096) return null
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.userInfo != null) return null
        if (uri.host.isNullOrEmpty()) return null
        return uri
    }

    private fun isPublicHost(host: String): Boolean {
        if (host == "localhost" || !host.contains('.')) return false
        if (host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".lan")) {
            return false
        }
        // A direct IP is blocked as a page by the policy already; never warm one either.
        if (host.contains(':')) return false
        if (host.split('.').all { part -> part.isNotEmpty() && part.all { it.isDigit() } }) {
            return false
        }
        return true
    }

    private fun sameDocument(uri: URI, currentUrl: String?): Boolean {
        val current = parseHttp(currentUrl) ?: return false
        return uri.scheme.equals(current.scheme, ignoreCase = true) &&
            uri.host.equals(current.host, ignoreCase = true) &&
            (uri.path ?: "/") == (current.path ?: "/") &&
            (uri.query ?: "") == (current.query ?: "")
    }

    /**
     * Links that do something instead of showing something. A prefetch is a real GET with
     * his cookies, so a logout, a delete, a checkout or a download must never be fetched
     * because his finger passed over it — and a login page is not warmed either, so the
     * rule stays simple enough to trust.
     */
    private fun isActionLike(uri: URI): Boolean {
        val path = (uri.path ?: "").lowercase()
        val segments = path.split('/').filter { it.isNotEmpty() }
        if (segments.any { it in ACTION_SEGMENTS }) return true
        if (segments.any { segment ->
                ACTION_PREFIXES.any { segment.startsWith(it) }
            }
        ) {
            return true
        }
        val extension = path.substringAfterLast('.', "")
        if (extension in DOWNLOAD_EXTENSIONS) return true

        val query = uri.query ?: return false
        for (pair in query.split('&')) {
            val key = pair.substringBefore('=').lowercase()
            val value = pair.substringAfter('=', "").lowercase()
            if (key in ACTION_QUERY_KEYS) return true
            if (key == "action" || key == "do" || key == "op") {
                if (value in ACTION_QUERY_VALUES) return true
            }
            // An absolute address riding in a parameter is a redirector or a proxy shape,
            // not a page to fetch early.
            if (value.startsWith("http://") || value.startsWith("https://") ||
                value.startsWith("//") || value.contains("%3a%2f%2f")
            ) {
                return true
            }
        }
        return false
    }

    private fun extensionOf(url: String?): String {
        if (url.isNullOrBlank()) return ""
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.substringAfterLast('.', "")
    }

    private val ACTION_SEGMENTS = setOf(
        "login", "log-in", "signin", "sign-in", "logout", "log-out", "signout", "sign-out",
        "register", "signup", "sign-up", "checkout", "cart", "basket", "order", "orders",
        "pay", "payment", "billing", "delete", "remove", "destroy", "unsubscribe",
        "subscribe", "follow", "unfollow", "like", "vote", "submit", "api",
        "oauth", "auth", "account", "settings", "admin", "download", "downloads",
        "add-to-cart", "wishlist", "bookmark", "share", "print", "export", "import",
    )

    private val ACTION_PREFIXES = listOf(
        "login", "logout", "signin", "signout", "checkout", "delete", "remove",
    )

    private val DOWNLOAD_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "apk", "exe", "msi", "dmg", "iso",
        "img", "bin", "deb", "rpm", "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "mp3", "mp4", "mkv", "avi", "mov", "webm", "ogg", "wav", "flac", "epub", "mobi",
    )

    private val ACTION_QUERY_KEYS = setOf(
        "logout", "signout", "delete", "remove", "token", "session", "sessionid",
        "access_token", "auth", "password", "passwd", "otp", "code", "redirect",
        "redirect_uri", "returnurl", "return_url", "next", "continue", "url", "u",
        "target", "dest", "destination", "goto", "out", "ref_url",
    )

    private val ACTION_QUERY_VALUES = setOf(
        "delete", "remove", "logout", "signout", "submit", "post", "checkout",
        "add", "edit", "update", "create", "save", "send", "pay",
    )
}
