package com.safeweb.browser.policy

import java.util.Locale

/**
 * A leftmost label that looks generated rather than chosen.
 *
 * The proxy fronts rotate a random subdomain on an ordinary domain every few days, and the
 * domain itself is often one we have never seen. The address is the only thing that stays
 * the same shape, so the shape is what this rule reads.
 *
 * Deliberately narrow, because a false positive here closes a page for good:
 *  - only the leftmost label is read, and only when the rest of the domain is not already
 *    known to the allowlist, essentials or the name-rule table (the caller checks that),
 *  - the label has to be at least nine characters and four letters, which is what the live
 *    corpus carries: nine and ten character tokens, one of them with no digit at all,
 *  - no digits: the label is caught only when fewer than a fifth of its letters are vowels,
 *    which no ordinary English word is (stackoverflow is 0.31, javascript 0.30, and the
 *    corpus token tzbhumlbqj is 0.10),
 *  - digits scattered among the letters: caught. A generated token interleaves them, while a
 *    person writes a year or a number in one run (shop2024, web2024conf, iphone15pro),
 *  - digits in one run: caught only when a digit sits before the last letter and at most a
 *    third of the letters are vowels, which keeps myaccount2024 and iphone15pro out,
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
    private const val MIN_LETTERS = 4
    private const val MAX_VOWEL_RATIO = 0.34
    private const val PURE_VOWEL_RATIO = 0.20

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
            return if (vowelRatio < PURE_VOWEL_RATIO) label else null
        }
        // Scattered digits: a letter sits between the first and the last one. Nobody writes a
        // number that way, and every token in the corpus does.
        val firstDigit = label.indexOfFirst { it.isDigit() }
        val lastDigit = label.indexOfLast { it.isDigit() }
        val scattered = label.substring(firstDigit, lastDigit + 1).any { it.isLetter() }
        if (scattered) return label
        // One run of digits, the way a person writes: keep the label only if it is vowel-poor
        // and the digits are not simply the tail of a word (shop2024, account123).
        if (vowelRatio > MAX_VOWEL_RATIO) return null
        val lastLetter = label.indexOfLast { it.isLetter() }
        if (lastLetter <= 0) return null
        if (label.substring(0, lastLetter).none { it.isDigit() }) return null
        return label
    }
}
