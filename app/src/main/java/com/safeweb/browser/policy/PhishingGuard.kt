package com.safeweb.browser.policy

import java.net.IDN
import java.util.Locale

/**
 * Lookalike-domain scoring: the address that reads like a brand and resolves to somebody
 * else. Pure logic, no Android, so the rules are unit-tested on their own.
 *
 * This only ever warns. The policy gate runs first and its refusals stand: a host the
 * tables close never reaches this check, and proceeding past a warning here opens nothing
 * the gate closed. BrandWordRule already hard-blocks a brand label stacked in front of a
 * stranger's domain for its nine brands; this covers the wider set, the misspellings, the
 * homoglyphs and the mixed scripts, where a warning is the right answer because a real
 * site can occasionally look like this.
 */
object PhishingGuard {

    enum class Reason {
        /** Letters from two scripts in one label, as in a Cyrillic а inside a Latin name. */
        MIXED_SCRIPT,

        /** After folding lookalike characters the name is exactly a brand: paypa1, g00gle. */
        CONFUSABLE_BRAND,

        /** One or two edits from a brand name: goggle, facebok, instgram. */
        LOOKALIKE_BRAND,

        /** A brand label in front of a domain that is not the brand's: paypal.evil.com. */
        BRAND_IN_SUBDOMAIN,

        /** A brand inside the registrable name with words around it: paypal-secure.com. */
        BRAND_IN_LABEL,

        /** The brand's own name on a TLD the brand does not use: google.xyz. */
        BRAND_ON_ODD_TLD,

        /** A TLD that shows up in phishing far more than in ordinary sites. */
        SUSPICIOUS_TLD,

        /** Credentials in the address, so the eye reads the wrong host: google.com@evil.com. */
        USERINFO_TRICK,

        /** An xn-- label. Shown decoded; only suspicious with something else beside it. */
        PUNYCODE,

        /** A shortener whose destination could not be read before opening it. */
        HIDDEN_DESTINATION,

        /** Shape that ordinary sites rarely have: many hyphens, many digits, deep nesting. */
        ODD_SHAPE,
    }

    data class Assessment(
        val score: Int,
        val reasons: List<Reason>,
        /** The host as a person should read it: punycode decoded. */
        val displayHost: String,
        /** The brand this address resembles, when one was matched. */
        val brand: String?,
    ) {
        val warn: Boolean get() = score >= WARN_THRESHOLD
    }

    const val WARN_THRESHOLD = 50

    /** Brand label to the registrable domains that brand actually owns. Kept small and local. */
    private val BRANDS: Map<String, Set<String>> = mapOf(
        "google" to setOf(
            "google.com", "google.co.uk", "google.com.eg", "google.de", "google.fr",
            "googleapis.com", "googleusercontent.com", "googlevideo.com", "gstatic.com",
            "withgoogle.com", "goo.gl", "google.dev",
        ),
        "youtube" to setOf("youtube.com", "youtu.be", "ytimg.com", "youtube-nocookie.com"),
        "facebook" to setOf("facebook.com", "fb.com", "fbcdn.net", "messenger.com", "fb.me", "meta.com"),
        "instagram" to setOf("instagram.com", "cdninstagram.com"),
        "whatsapp" to setOf("whatsapp.com", "whatsapp.net", "wa.me"),
        "telegram" to setOf("telegram.org", "telegram.me", "t.me"),
        "microsoft" to setOf(
            "microsoft.com", "microsoftonline.com", "office.com", "office.net", "live.com",
            "outlook.com", "bing.com", "msn.com", "azure.com", "windows.com", "xbox.com",
            "skype.com", "github.com", "linkedin.com",
        ),
        "apple" to setOf("apple.com", "icloud.com", "apple.co.uk"),
        "amazon" to setOf("amazon.com", "amazon.co.uk", "amazon.de", "amazon.eg", "amazonaws.com", "amzn.to"),
        "paypal" to setOf("paypal.com", "paypal.me", "paypal.co.uk"),
        "netflix" to setOf("netflix.com"),
        "twitter" to setOf("twitter.com", "x.com", "t.co"),
        "snapchat" to setOf("snapchat.com", "snap.com"),
        "tiktok" to setOf("tiktok.com", "tiktokcdn.com", "musical.ly"),
        "binance" to setOf("binance.com", "binance.me"),
        "coinbase" to setOf("coinbase.com"),
        "vodafone" to setOf("vodafone.com", "vodafone.com.eg", "vodafone.co.uk", "vodafone.de"),
        "orange" to setOf("orange.com", "orange.eg", "orange.fr"),
        "etisalat" to setOf("etisalat.eg", "etisalat.ae", "eand.com"),
        "instapay" to setOf("instapay.eg"),
        "fawry" to setOf("fawry.com", "fawry.eg"),
        "alahly" to setOf("nbe.com.eg", "alahly.com.eg"),
        "cib" to setOf("cibeg.com"),
        "roblox" to setOf("roblox.com", "rbxcdn.com"),
        "steam" to setOf("steampowered.com", "steamcommunity.com"),
        "discord" to setOf("discord.com", "discord.gg", "discordapp.com"),
        "spotify" to setOf("spotify.com"),
        "adobe" to setOf("adobe.com"),
        "dropbox" to setOf("dropbox.com"),
        "yahoo" to setOf("yahoo.com"),
        "wikipedia" to setOf("wikipedia.org", "wikimedia.org"),
    )

    private val SUSPICIOUS_TLDS = setOf(
        "zip", "mov", "top", "xyz", "click", "link", "work", "party", "gq", "tk", "ml",
        "cf", "ga", "buzz", "rest", "quest", "lol", "icu", "sbs", "cyou", "monster",
        "live", "online", "site", "website", "space", "fun", "uno", "best", "today",
    )

    /**
     * Whether [tld] is one a real brand plausibly owns its own name on. Every two-letter
     * country code counts unless it is one of the free-for-anything endings below, because
     * a brand on its own country domain (example.com.eg, example.co.il) is ordinary and
     * warning about it is noise he would learn to click through.
     */
    private fun isOrdinaryTld(tld: String): Boolean {
        if (tld in ORDINARY_TLDS) return true
        if (tld in SUSPICIOUS_TLDS) return false
        return tld.length == 2 && tld.all { it in 'a'..'z' }
    }

    /** TLDs a brand plausibly owns its name on, country domains included. */
    private val ORDINARY_TLDS = setOf(
        "com", "net", "org", "io", "co", "me", "app", "dev", "eg", "uk", "de", "fr", "ae",
        "sa", "jo", "kw", "qa", "bh", "om", "ma", "tn", "dz", "ly", "sd", "iq", "lb", "ps",
        "us", "ca", "au", "in", "br", "tr", "es", "it", "nl", "se", "no", "dk", "fi", "pl",
        "info", "biz", "tv", "cc", "mobi", "name", "pro", "edu", "gov", "mil", "int",
    )

    /** Second-level suffixes under which the registrable name is three labels, not two. */
    private val SECOND_LEVEL = setOf(
        "co.uk", "org.uk", "com.eg", "org.eg", "net.eg", "gov.eg", "edu.eg", "com.au",
        "com.br", "com.tr", "com.sa", "com.ae", "com.kw", "com.qa", "co.jp", "co.kr",
        "com.mx", "com.ar", "com.co", "co.in", "com.sg", "com.hk", "com.tw", "co.za",
        "com.ng", "com.pk", "com.bd", "com.vn", "com.ph", "com.my", "co.id", "com.pl",
    )

    /** Hosts that are ours or the machine itself: never warned about, never upgraded. */
    fun isInternalOrLocal(host: String?): Boolean {
        val h = host?.lowercase(Locale.US)?.trimEnd('.') ?: return true
        if (h.isEmpty()) return true
        if (h == "appassets.androidplatform.net") return true
        return HttpsGuard.isLocalHost(h)
    }

    /**
     * Scores one address. Anything that is not an http(s) page with a host scores zero:
     * internal pages (about:, file:, the block page's own assets) are never warned about.
     */
    fun assess(url: String): Assessment {
        val parsed = parse(url) ?: return Assessment(0, emptyList(), "", null)
        val host = parsed.host
        if (isInternalOrLocal(host)) return Assessment(0, emptyList(), host, null)

        val labels = host.split('.').filter { it.isNotEmpty() }
        if (labels.size < 2) return Assessment(0, emptyList(), host, null)
        val decodedLabels = labels.map { decodeLabel(it) }
        val displayHost = decodedLabels.joinToString(".")
        val registrable = registrableLabels(labels)
        val sld = decodedLabels[labels.size - registrable.size]
        val tld = labels.last()
        val registrableName = registrable.joinToString(".")

        val reasons = linkedSetOf<Reason>()
        var score = 0
        var brand: String? = null

        if (parsed.hasUserInfo) {
            reasons += Reason.USERINFO_TRICK
            score += 60
        }
        if (labels.any { it.startsWith("xn--") }) {
            reasons += Reason.PUNYCODE
            score += 10
        }
        if (decodedLabels.any { mixesScripts(it) }) {
            reasons += Reason.MIXED_SCRIPT
            score += 60
        }
        if (tld in SUSPICIOUS_TLDS) {
            reasons += Reason.SUSPICIOUS_TLD
            score += 25
        }
        if (oddShape(sld, labels)) {
            reasons += Reason.ODD_SHAPE
            score += 15
        }

        val foldedSld = foldConfusables(sld)
        for ((name, homes) in BRANDS) {
            if (registrableName in homes || homes.any { host == it || host.endsWith(".$it") }) {
                continue
            }
            // A brand label stacked in front of somebody else's domain.
            val subdomainLabels = decodedLabels.dropLast(registrable.size)
            if (name in subdomainLabels || name in subdomainLabels.map { foldConfusables(it) }) {
                reasons += Reason.BRAND_IN_SUBDOMAIN
                score = maxOf(score, 70)
                brand = name
                continue
            }
            when {
                sld == name -> {
                    if (!isOrdinaryTld(tld)) {
                        reasons += Reason.BRAND_ON_ODD_TLD
                        score = maxOf(score, 65)
                        brand = name
                    }
                }
                foldedSld == name -> {
                    reasons += Reason.CONFUSABLE_BRAND
                    score = maxOf(score, 80)
                    brand = name
                }
                // The brand has to end a word of the label, not sit inside one:
                // securepaypal-login.com and paypal-secure.com are lookalikes, while
                // googletagmanager.com and facebookmail.com are the company's own
                // infrastructure, where the brand runs on into another word.
                sld.split('-', '_').map { foldConfusables(it) }
                    .any { it == name || (it.length > name.length && it.endsWith(name)) } &&
                    name.length >= 4 -> {
                    reasons += Reason.BRAND_IN_LABEL
                    score = maxOf(score, 60)
                    brand = name
                }
                isLookalike(foldedSld, name) -> {
                    reasons += Reason.LOOKALIKE_BRAND
                    score = maxOf(score, 70)
                    brand = name
                }
            }
        }

        return Assessment(score, reasons.toList(), displayHost, brand)
    }

    private fun oddShape(sld: String, labels: List<String>): Boolean {
        if (sld.count { it == '-' } >= 3) return true
        val digits = sld.count { it.isDigit() }
        if (digits >= 4 && digits * 2 >= sld.length) return true
        if (labels.size >= 5) return true
        return false
    }

    private fun isLookalike(candidate: String, brand: String): Boolean {
        if (brand.length < 5 || candidate.length < 4) return false
        val limit = if (brand.length >= 9) 2 else 1
        if (kotlin.math.abs(candidate.length - brand.length) > limit) return false
        return editDistance(candidate, brand, limit) <= limit
    }

    /** Levenshtein with an early stop once every cell in a row is over [limit]. */
    internal fun editDistance(a: String, b: String, limit: Int = Int.MAX_VALUE): Int {
        var prevPrev = IntArray(b.length + 1)
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                // A transposition (googel) is one slip of the fingers, not two.
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    cur[j] = minOf(cur[j], prevPrev[j - 2] + 1)
                }
                rowMin = minOf(rowMin, cur[j])
            }
            if (rowMin > limit) return limit + 1
            prevPrev = prev
            prev = cur
        }
        return prev[b.length]
    }

    /**
     * Folds the characters that are swapped to fake a name onto the letters they imitate:
     * digits for letters, rn for m, and the Cyrillic/Greek/Armenian homoglyphs.
     */
    internal fun foldConfusables(label: String): String {
        val out = StringBuilder(label.length)
        var i = 0
        val s = label.lowercase(Locale.US)
        while (i < s.length) {
            val pair = if (i + 1 < s.length) s.substring(i, i + 2) else ""
            when {
                pair == "rn" -> { out.append('m'); i += 2 }
                pair == "vv" -> { out.append('w'); i += 2 }
                else -> {
                    val c = s[i]
                    val folded = CONFUSABLES[c]
                    when {
                        folded != null -> out.append(folded)
                        c == '-' || c == '_' -> Unit
                        else -> out.append(c)
                    }
                    i++
                }
            }
        }
        return out.toString()
    }

    private val CONFUSABLES: Map<Char, Char> = mapOf(
        '0' to 'o', '1' to 'l', '3' to 'e', '4' to 'a', '5' to 's', '7' to 't',
        '@' to 'a', '$' to 's', '!' to 'i', '|' to 'l',
        // Cyrillic homoglyphs
        'а' to 'a', 'е' to 'e', 'о' to 'o', 'р' to 'p', 'с' to 'c', 'х' to 'x',
        'у' to 'y', 'к' to 'k', 'м' to 'm', 'н' to 'h', 'т' to 't', 'в' to 'b',
        'і' to 'i', 'ј' to 'j', 'ѕ' to 's', 'һ' to 'h', 'ԁ' to 'd', 'ԝ' to 'w',
        // Greek homoglyphs
        'α' to 'a', 'ε' to 'e', 'ο' to 'o', 'ρ' to 'p', 'τ' to 't', 'υ' to 'u',
        'χ' to 'x', 'κ' to 'k', 'ν' to 'v', 'ι' to 'i', 'η' to 'n', 'μ' to 'u',
        // Armenian homoglyphs
        'ա' to 'a', 'ե' to 'e', 'ո' to 'n', 'ր' to 'p', 'ս' to 'u', 'խ' to 'x',
        'հ' to 'h', 'մ' to 'm', 'տ' to 't', 'ց' to 'g', 'գ' to 'q',
        // Fullwidth and accented Latin that reads as the plain letter
        'ａ' to 'a', 'ｅ' to 'e', 'ｏ' to 'o', 'ｐ' to 'p', 'ｃ' to 'c', 'ｌ' to 'l',
        'à' to 'a', 'á' to 'a', 'â' to 'a', 'ä' to 'a', 'è' to 'e', 'é' to 'e',
        'ê' to 'e', 'ë' to 'e', 'ì' to 'i', 'í' to 'i', 'î' to 'i', 'ï' to 'i',
        'ò' to 'o', 'ó' to 'o', 'ô' to 'o', 'ö' to 'o', 'ù' to 'u', 'ú' to 'u',
        'û' to 'u', 'ü' to 'u', 'ý' to 'y', 'ÿ' to 'y', 'ç' to 'c', 'ñ' to 'n',
    )

    private enum class Script { LATIN, CYRILLIC, GREEK, ARABIC, HEBREW, ARMENIAN, GEORGIAN, CJK, OTHER }

    private fun scriptOf(c: Char): Script? = when (c.code) {
        in 0x41..0x5A, in 0x61..0x7A, in 0xC0..0x24F, in 0xFF21..0xFF5A -> Script.LATIN
        in 0x370..0x3FF -> Script.GREEK
        in 0x400..0x4FF -> Script.CYRILLIC
        in 0x530..0x58F -> Script.ARMENIAN
        in 0x590..0x5FF -> Script.HEBREW
        in 0x600..0x6FF, in 0x750..0x77F, in 0x8A0..0x8FF -> Script.ARABIC
        in 0x10A0..0x10FF -> Script.GEORGIAN
        // Han, kana and hangul mix legitimately in one name, so they are one group here.
        in 0x3040..0x30FF, in 0x3400..0x9FFF, in 0xAC00..0xD7AF -> Script.CJK
        else -> if (c.isLetter()) Script.OTHER else null
    }

    internal fun mixesScripts(label: String): Boolean {
        val scripts = label.mapNotNull { scriptOf(it) }.toSet()
        return scripts.size >= 2
    }

    private fun decodeLabel(label: String): String {
        if (!label.startsWith("xn--")) return label
        return runCatching { IDN.toUnicode(label, IDN.ALLOW_UNASSIGNED) }
            .getOrDefault(label)
            .ifEmpty { label }
    }

    private fun registrableLabels(labels: List<String>): List<String> {
        if (labels.size <= 2) return labels
        val lastTwo = labels.takeLast(2).joinToString(".")
        return if (lastTwo in SECOND_LEVEL) labels.takeLast(3) else labels.takeLast(2)
    }

    private class Parsed(val host: String, val hasUserInfo: Boolean)

    /** Just enough of a URL to find the host and whether credentials hide in front of it. */
    private fun parse(url: String): Parsed? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = url.substring(0, schemeEnd).lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") return null
        val rest = url.substring(schemeEnd + 3)
        val authority = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return null
        val hasUserInfo = authority.contains('@')
        val hostPort = authority.substringAfterLast('@')
        val host = if (hostPort.startsWith("[")) {
            hostPort.substringBefore(']').trim('[', ']')
        } else {
            hostPort.substringBefore(':')
        }.lowercase(Locale.US).trimEnd('.')
        if (host.isEmpty()) return null
        return Parsed(host, hasUserInfo)
    }
}
