package com.safeweb.browser.filter

import java.util.Locale

/**
 * The pure half of the remote ad/tracker filter lists: turning list text into a set of hosts,
 * and deciding whether a downloaded list may replace the one already on the phone.
 *
 * No Android here on purpose, so every rule below is unit-tested on the JVM.
 *
 * Only the network-level, whole-host subset of the Adblock Plus syntax is accepted:
 *
 *  - `||ads.example.com^`          block the host and its subdomains
 *  - `@@||cdn.example.com^`        exception for that host (subtracted, never added)
 *  - `0.0.0.0 ads.example.com`     hosts-file form
 *  - `ads.example.com`             plain domain form
 *  - `*.ads.example.com`           wildcard form, read as the host itself
 *
 * Everything else is refused rather than approximated, because approximating is how a filter
 * breaks pages: cosmetic rules (`##`), path rules (`||host/path`), rules with options
 * (`$third-party`, `$domain=...`), regular expressions and URL-substring rules are all left
 * out. A rule that was written for one path or one page must not become a block on a whole
 * host. The shipped `ads-h64.bin` table and the cosmetic filter keep doing their own jobs;
 * this list only ever adds whole-host subresource blocks on top of them.
 */
object FilterListUpdate {

    /** One parsed list. [hosts] already has the list's own exceptions subtracted. */
    class Parsed(
        val hosts: Set<String>,
        val exceptions: Set<String>,
        /** The `! Version:` / `# Version:` header, when the list carries one. */
        val version: String?,
        val totalLines: Int,
        val acceptedLines: Int,
        val rejectedLines: Int,
    )

    enum class Verdict {
        ACCEPT,

        /** Fewer hosts than the floor for this source: truncated or wrong file. */
        TOO_FEW,

        /** More hosts than the ceiling: not the list we asked for. */
        TOO_MANY,

        /** The new set shrank to less than half of the one in use. */
        SHRANK,

        /** The version header went backwards. */
        OLDER_VERSION,
    }

    /** Hard ceiling for one combined update, whatever the sources claim. */
    const val MAX_HOSTS = 800_000

    private val LABEL = Regex("[a-z0-9]([a-z0-9-]*[a-z0-9])?")
    private val VERSION_LINE = Regex("(?i)^[!#]\\s*version\\s*:\\s*(\\S+)")

    /**
     * Parses [text] line by line. Never throws on bad input: a line that is not a safe
     * whole-host rule is counted as rejected and skipped.
     */
    fun parse(text: String): Parsed {
        val hosts = HashSet<String>()
        val exceptions = HashSet<String>()
        var version: String? = null
        var total = 0
        var accepted = 0
        var rejected = 0

        for (raw in text.lineSequence()) {
            total++
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("!") || line.startsWith("#")) {
                if (version == null) {
                    VERSION_LINE.find(line)?.let { version = it.groupValues[1] }
                }
                continue
            }
            if (line.startsWith("[") && line.endsWith("]")) continue // [Adblock Plus 2.0]

            val exception = line.startsWith("@@")
            val body = if (exception) line.substring(2) else line
            val host = hostOf(body)
            if (host == null) {
                rejected++
                continue
            }
            accepted++
            if (exception) exceptions.add(host) else hosts.add(host)
        }

        // An exception for a host also covers the hosts under it, the same way a block does.
        // The check walks the host's own labels (a.b.c -> a.b.c, b.c, c) instead of testing
        // every exception against every host: EasyPrivacy carries tens of thousands of
        // exceptions and the lists carry hundreds of thousands of hosts, and the product of
        // the two is minutes of work on the update thread for the same answer.
        if (exceptions.isNotEmpty()) {
            hosts.removeAll { host -> exceptionCovers(exceptions, host) }
        }
        return Parsed(hosts, exceptions, version, total, accepted, rejected)
    }

    /** Whether [exceptions] carries [host] itself or any parent of it. */
    fun exceptionCovers(exceptions: Set<String>, host: String): Boolean {
        if (exceptions.isEmpty()) return false
        if (host in exceptions) return true
        var dot = host.indexOf('.')
        while (dot >= 0) {
            if (host.substring(dot + 1) in exceptions) return true
            dot = host.indexOf('.', dot + 1)
        }
        return false
    }

    /**
     * The host a rule blocks outright, or null when the rule is anything narrower, wider or
     * stranger than that.
     */
    fun hostOf(rule: String): String? {
        var body = rule.trim()
        if (body.isEmpty()) return null

        // Cosmetic, scriptlet and snippet rules hide page elements; they are not network
        // blocks and this engine must never turn them into one.
        if (body.contains("##") || body.contains("#@#") || body.contains("#$#") ||
            body.contains("#%#") || body.contains("##+js")
        ) return null
        // Options narrow a rule to a page, a party or a resource type. Dropping them would
        // widen the rule to every page, so the rule is dropped instead.
        if (body.contains('$')) return null
        // Regular expressions and URL-substring rules cannot be read as a host.
        if (body.startsWith("/") || body.contains('*') && !body.startsWith("*.")) return null

        if (body.startsWith("||")) {
            body = body.substring(2)
            // `||host^` is the whole-host form. `||host/path` and `||host:port` are narrower.
            if (!body.endsWith("^")) return null
            body = body.dropLast(1)
            if (body.contains('/') || body.contains(':') || body.contains('^')) return null
        } else if (body.startsWith("|") || body.contains('|')) {
            return null
        } else {
            // Hosts-file form: an address, whitespace, then the host. Anything with more
            // fields than that is not a hosts line we trust.
            val fields = body.split(Regex("\\s+")).filter { it.isNotEmpty() }
            body = when {
                fields.size == 1 -> fields[0]
                fields.size == 2 && isAddress(fields[0]) -> fields[1]
                else -> return null
            }
            if (body.startsWith("*.")) body = body.substring(2)
            if (body.contains('/') || body.contains(':') || body.contains('^') ||
                body.contains('?') || body.contains('#')
            ) return null
        }
        return validHost(body)
    }

    /**
     * A host that is safe to block as a whole: at least two labels (a bare TLD entry would
     * block everything under it), ordinary label characters, no address literal, and a TLD
     * that is letters or punycode.
     */
    fun validHost(raw: String): String? {
        val host = raw.trim().trimEnd('.').lowercase(Locale.US)
        if (host.isEmpty() || host.length > 253) return null
        if (host == "localhost" || host.endsWith(".localhost")) return null
        if (isAddress(host)) return null
        val labels = host.split('.')
        if (labels.size < 2) return null
        for (label in labels) {
            if (label.isEmpty() || label.length > 63) return null
            if (!LABEL.matches(label)) return null
        }
        val tld = labels.last()
        if (tld.length < 2) return null
        if (!tld.all { it in 'a'..'z' } && !tld.startsWith("xn--")) return null
        return host
    }

    private fun isAddress(value: String): Boolean {
        if (value.contains(':')) return true // IPv6 literal, brackets already excluded above
        val parts = value.split('.')
        return parts.size == 4 && parts.all { part ->
            part.isNotEmpty() && part.all { it.isDigit() } &&
                (part.toIntOrNull()?.let { it in 0..255 } == true)
        }
    }

    /**
     * Whether [candidate] may replace the list in use. [previousHosts] is the count of the
     * list already on the phone (0 when there is none, so the shipped table alone is the
     * floor and a first download only has to clear [minHosts]).
     *
     * Every refusal keeps the old list working: a bad download is a reason to wait for the
     * next one, never a reason to browse unfiltered or over-filtered.
     */
    fun verdict(
        candidate: Parsed,
        minHosts: Int,
        previousHosts: Int,
        previousVersion: String?,
    ): Verdict {
        if (candidate.hosts.size < minHosts) return Verdict.TOO_FEW
        if (candidate.hosts.size > MAX_HOSTS) return Verdict.TOO_MANY
        if (previousHosts > 0 && candidate.hosts.size * 2 < previousHosts) return Verdict.SHRANK
        val newVersion = candidate.version
        if (newVersion != null && previousVersion != null &&
            compareVersions(newVersion, previousVersion) < 0
        ) return Verdict.OLDER_VERSION
        return Verdict.ACCEPT
    }

    /**
     * Dotted numeric versions (`2026.1231.1`, `202612311200`) compared number by number.
     * Anything that is not dotted numbers compares equal, so an unrecognised version format
     * can neither force nor block an update on its own.
     */
    fun compareVersions(a: String, b: String): Int {
        val left = numericParts(a) ?: return 0
        val right = numericParts(b) ?: return 0
        val length = maxOf(left.size, right.size)
        for (i in 0 until length) {
            val x = left.getOrElse(i) { 0L }
            val y = right.getOrElse(i) { 0L }
            if (x != y) return if (x < y) -1 else 1
        }
        return 0
    }

    private fun numericParts(version: String): List<Long>? {
        val parts = version.trim().split('.')
        if (parts.isEmpty() || parts.any { it.isEmpty() || !it.all { c -> c.isDigit() } }) return null
        return parts.map { it.toLongOrNull() ?: return null }
    }

    /**
     * Removes every entry that would block [protectedHosts] or a parent of one of them, so a
     * list can never cut off the hosts the next update is fetched from.
     */
    fun withoutProtected(hosts: Set<String>, protectedHosts: Collection<String>): Set<String> {
        if (protectedHosts.isEmpty()) return hosts
        val protected = protectedHosts.mapNotNull { validHost(it) }
        return hosts.filterTo(HashSet()) { host ->
            protected.none { it == host || it.endsWith(".$host") }
        }
    }
}
