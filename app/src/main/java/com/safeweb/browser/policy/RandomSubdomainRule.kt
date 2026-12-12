package com.safeweb.browser.policy

import java.util.Locale

/**
 * A leftmost label that looks generated rather than chosen.
 *
 * The proxy fronts rotate a random subdomain on an ordinary domain every few days, and the
 * domain itself is often one we have never seen. The address is the only thing that stays
 * the same shape, so the shape is what this rule reads: a long label, mixed letters and
 * digits, too few vowels to be a word.
 *
 * Deliberately narrow, because a false positive here closes a page for good:
 *  - only the leftmost label is read, and only when the rest of the domain is not already
 *    known to the allowlist, essentials or the name-rule table (the caller checks that),
 *  - the label has to be at least nine characters and four letters, and it has to be
 *    vowel-poor in one of two ways: a single digit with at most a third vowels, or no
 *    digits at all with fewer than a third, which no ordinary word is. A ten-character
 *    token with one digit, and a ten-letter token with a single vowel, both read as
 *    generated, and the live corpus of proxy links is full of exactly those two shapes,
 *  - the common host prefixes are listed out, so a machine name like "www2" or "mail3" never
 *    trips it.
 *
 * What it will still catch, and that is the price: a real service that puts a long random
 * token in front of its own domain, where that domain is not on any list we ship. Every
 * known case of that today sits on a domain the shared-hosting class already closes
 * (vercel.app, netlify.app, github.io, readthedocs.io and the rest), so the marginal loss is
 * a small site doing that on its own unlisted domain.
 */
object RandomSubdomainRule {

    private const val MIN_LENGTH = 9
    private const val MIN_DIGITS = 2
    private const val MIN_LETTERS = 4
    private const val MAX_VOWEL_RATIO = 0.34
    private const val PURE_VOWEL_RATIO = 1.0 / 3.0

    /** Ordinary left labels that can carry digits without being random. */
    private val ORDINARY = setOf(
        "www", "www2", "www3", "mail", "mail2", "smtp", "pop", "pop3", "imap", "webmail",
        "ns1", "ns2", "ns3", "dns", "dns1", "dns2", "ftp", "sftp", "ssh", "vpn", "proxy",
        "cdn", "cdn1", "cdn2", "static", "assets", "asset", "img", "images", "image", "media",
        "video", "files", "file", "download", "downloads", "upload", "docs", "doc", "help",
        "support", "status", "api", "api2", "app", "apps", "dev", "test", "staging", "stage",
        "beta", "alpha", "demo", "preview", "sandbox", "admin", "portal", "login", "auth",
        "account", "accounts", "secure", "shop", "store", "blog", "news", "forum", "wiki",
        "m", "mobile", "web", "link", "links", "go", "redirect", "edge", "node1", "node2",
        "server", "server1", "host", "host1", "ipv4", "ipv6", "autodiscover", "autoconfig",
    )

    /** The generated label, or null when the host does not have one. */
    fun hit(host: String): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return null
        val label = h.substringBefore('.')
        // A bare domain has no leftmost label of its own to judge.
        if (label == h) return null
        if (label.length < MIN_LENGTH) return null
        if (label in ORDINARY) return null
        // A label with a dot in it is not a label; anything else that is not a letter or a
        // digit makes it a machine name or a mistake, and neither is what this looks for.
        for (c in label) {
            if (!c.isLetterOrDigit()) return null
        }
        val digits = label.count { it.isDigit() }
        val letters = label.count { it.isLetter() }
        if (letters < MIN_LETTERS) return null
        // A word has vowels in it. A generated token usually does not.
        val vowels = label.count { it == 'a' || it == 'e' || it == 'i' || it == 'o' || it == 'u' }
        val vowelRatio = vowels.toDouble() / letters
        if (digits == 0) {
            // No digits at all, so the vowel count is the only thing left that marks a token.
            if (vowelRatio >= PURE_VOWEL_RATIO) return null
            return label
        }
        if (digits < MIN_DIGITS) {
            // One digit is enough only when the label is vowel-poor as well, which is the
            // shape the live corpus carries: nine or ten characters, one digit, no word.
            if (vowelRatio >= MAX_VOWEL_RATIO) return null
            return label
        }
        // A person puts the number at the end: shop2024, account123. A generated token mixes
        // them, so a digit has to appear before the last letter, which is what keeps
        // "myaccount2024" out of this rule.
        val lastLetter = label.indexOfLast { it.isLetter() }
        if (lastLetter <= 0) return null
        if (label.substring(0, lastLetter).none { it.isDigit() }) return null
        if (vowelRatio > MAX_VOWEL_RATIO) return null
        return label
    }
}
