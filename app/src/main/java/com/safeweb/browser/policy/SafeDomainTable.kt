// In-app policy for the four shipped tables (assets/policy/*.bin):
//   hard-block-h64.bin        blocked on every request, navigation or subresource:
//                             adult content, gambling, DoH/VPN/Tor/proxy bypass, and
//                             the adult and gambling TLDs. 824,358 entries, 6.3 MB.
//   safe-domains-h64.bin      may open as a top-level page. 67,997 entries, 531 KB:
//                             21,473 verified names plus Tranco and 40 public category
//                             rankings, all subtracted. See MANIFEST.txt.
//   adult-platform-h64.bin    never a top-level page: platforms that host unmoderated adult
//                             content. 8 entries, 64 B. Beats the allowlist.
//   dating-h64.bin            never a top-level page: dating and hookup services, a class of
//                             their own. Beats the allowlist.
//   random-chat-h64.bin       never a top-level page: stranger-chat and roulette services.
//   shared-hosting-h64.bin    never a top-level page (anonymous hosting), but its
//                             content still loads as a subresource. 4,741 class entries.
//   essentials-h64.bin        allowed even though not popular: .gov, .gov.eg,
//                             Egyptian banks, telecom, utilities. 18,042 entries.
//
// All four files are: N * 8 bytes, each a 64-bit FNV-1a hash of a domain, little-endian,
// sorted ascending as UNSIGNED 64-bit values.
//
// An entry may be a full domain or a bare TLD ("gov", "gov.eg", "casino"). A bare TLD
// entry is a grant for everything under it, which is how every .gov and .gov.eg domain
// is allowed and how whole adult TLDs are blocked.
//
// Kotlin Long is signed, so every comparison here must be unsigned. A signed comparison
// silently breaks lookups for roughly half of the table.

package com.safeweb.browser.policy

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

object DomainHash {
    private const val FNV_OFFSET = -0x340d631b7bdddcdbL // 0xcbf29ce484222325 as a signed Long
    private const val FNV_PRIME = 0x100000001b3L

    /** FNV-1a, 64-bit, over the UTF-8 bytes of the lowercased domain. */
    fun of(domain: String): Long {
        var h = FNV_OFFSET
        for (b in domain.lowercase().toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toLong() and 0xffL)
            h *= FNV_PRIME
        }
        return h
    }

    /** Kotlin Long is signed; comparing as unsigned is what the table is sorted by. */
    fun unsignedLess(a: Long, b: Long): Boolean =
        (a xor Long.MIN_VALUE) < (b xor Long.MIN_VALUE)
}

/** One memory-mapped hash table. */
class HashTable(file: File) {
    private val buf: ByteBuffer = file.inputStream().channel
        .map(FileChannel.MapMode.READ_ONLY, 0, file.length())
        .order(ByteOrder.LITTLE_ENDIAN)
    private val size: Int = (file.length() / 8).toInt()

    private fun has(target: Long): Boolean {
        var lo = 0
        var hi = size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = buf.getLong(mid * 8)
            if (v == target) return true
            if (DomainHash.unsignedLess(v, target)) lo = mid + 1 else hi = mid - 1
        }
        return false
    }

    /** Direct membership test on a hash value. Used by the table tests. */
    fun containsHash(value: Long): Boolean = has(value)

    /**
     * True if the host, or any parent suffix of it, is in the table. The walk goes all
     * the way down to the last label so a bare TLD entry matches every host under it.
     */
    fun matches(host: String): Boolean {
        var h = host.lowercase().trimEnd('.')
        if (h.isEmpty()) return false
        while (true) {
            if (has(DomainHash.of(h))) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
        }
    }
}

enum class Decision { ALLOW, BLOCK }

/** Why a navigation was blocked, so the block page can say something true. */
enum class NavBlockReason {
    NONE,
    /** The host name itself matches the adult name rule. Blocked on every request. */
    ADULT_NAME,

    /**
     * A generated-looking leftmost label on a domain we do not know: the shape of a rotating
     * proxy front. No way past the page, like the hard block.
     */
    RANDOM_SUBDOMAIN,
    /** Flagged by exactly one adult list: blocked unless he allowed it from the decision list. */
    ADULT_SUSPECT,
    NOT_LISTED,
    SHARED_HOSTING,
    /** Not an adult site, but a platform that hosts unmoderated adult content. Beats the allowlist. */
    ADULT_PLATFORM,
    /** A dating or hookup service. Beats the allowlist. */
    DATING,
    /** Random chat or video roulette: pairs strangers with strangers. Beats the allowlist. */
    RANDOM_CHAT,
    HARD_BLOCKED,
    PROXY,

    /** The page text itself contained a blocked word. The site is not blacklisted. */
    WORD,

    /**
     * A web page served from object storage: a static site in a bucket, which is what the
     * proxy in his corpus was. Permanent, like the other proxy classes, because a bucket that
     * serves a page is a page nobody vetted. Decided after load, on the response content type.
     */
    OBJECT_STORAGE,

    /**
     * A bait word in front of a domain that has nothing to do with it: the shape of a proxy
     * front. Permanent, with the other proxy classes, because a password he holds himself is
     * only a speed bump at the moment he is least able to refuse it.
     */
    BAIT_WORD,

    /**
     * The page wrote almost nothing of its own and pulls its scripts or frames from a host
     * nobody vetted: a shell around content fetched elsewhere, or a page that paints its
     * text instead of writing it. Decided after load, from the rendered page.
     */
    SHELL,

    /**
     * Not a web page at all: intent://, market://, a custom scheme. SafeWeb refuses it rather
     * than handing it to another app, and says so instead of doing nothing.
     */
    SCHEME,
}

/**
 * The policy. Which file plays which role is read from assets/policy/classes.json rather
 * than assumed here, so a rebuilt table can add a class (or move one) without touching
 * this code. The roles are:
 *  - "noException": blocked on every request and never offered a countdown or password.
 *    Adult, gambling, proxy and (from the next rebuild) the social posting sites.
 *  - "allow": may open as a page.
 *  - "essentials": allowed even though not popular.
 *  - "sharedHosting": never a page, still loads as a subresource.
 */
class BrowserPolicy(
    noExceptionFiles: List<File>,
    allowFile: File,
    sharedHostingFile: File,
    essentialsFile: File,
    arabCctlFile: File,
    nameRuleAllowFile: File,
    adultSuspectFile: File?,
    adultNameTerms: List<String>,
    /** The ad list: subresources only, asked after essentials and the allowlist. */
    adsFile: File? = null,
    /** The known-sites table: the popularity layer. Below every class, above the password. */
    knownFile: File? = null,
    /**
     * Platforms that are not adult sites but host unmoderated adult content. This class wins
     * over the allowlist: being popular does not rescue a name that is in it.
     */
    adultPlatformFile: File? = null,
    /** Dating and hookup services. Its own class, and it beats the allowlist the same way. */
    datingFile: File? = null,
    /** Random chat and video roulette: pairs strangers with strangers. Beats the allowlist. */
    randomChatFile: File? = null,
) {
    private val hardBlock = noExceptionFiles.map { HashTable(it) }
    private val allow = HashTable(allowFile)
    private val sharedHosting = HashTable(sharedHostingFile)
    private val essentials = HashTable(essentialsFile)
    private val arabCctl = HashTable(arabCctlFile)
    private val nameRuleAllow = HashTable(nameRuleAllowFile)
    /** Optional: the one-list tier. Absent until the split data ships, and then no host is suspect. */
    private val adultSuspect = adultSuspectFile?.let { HashTable(it) }
    private val terms = adultNameTerms

    val hardBlockCount: Int = noExceptionFiles.sumOf { (it.length() / 8).toInt() }
    val allowCount: Int = (allowFile.length() / 8).toInt()
    val sharedHostingCount: Int = (sharedHostingFile.length() / 8).toInt()
    val essentialsCount: Int = (essentialsFile.length() / 8).toInt()
    val arabCctlCount: Int = (arabCctlFile.length() / 8).toInt()
    val nameRuleAllowCount: Int = (nameRuleAllowFile.length() / 8).toInt()
    val adsCount: Int = (adsFile?.length() ?: 0L).let { (it / 8).toInt() }
    val knownCount: Int = (knownFile?.length() ?: 0L).let { (it / 8).toInt() }
    val adultPlatformCount: Int = (adultPlatformFile?.length() ?: 0L).let { (it / 8).toInt() }

    /**
     * A platform that hosts unmoderated adult content without being an adult site itself:
     * Reddit, Tumblr, X, Imgur and 9GAG. Asked on the navigation and above every allowlist,
     * because the reason to close it is what the platform hosts, not what it is.
     */
    fun isAdultPlatform(host: String): Boolean = adultPlatform?.matches(host) == true

    /** A dating or hookup service: its own class, above the allowlist. */
    fun isDating(host: String): Boolean = dating?.matches(host) == true

    /** A random chat or video roulette service, which pairs strangers with strangers. */
    fun isRandomChat(host: String): Boolean = randomChat?.matches(host) == true

    /** The no-exception tables, checked on every single request. */
    fun hardBlocked(host: String): Boolean = hardBlock.any { it.matches(host) }

    /**
     * Order matters:
     *  1. The hard-block table wins on every request, navigation or subresource, so an
     *     allowed page cannot pull adult content in as an image, video or script, and
     *     cannot reach a proxy mirror. Nothing overrides it.
     *  2. Subresources that are not on the hard-block table always load. Gating them
     *     breaks pages that pull scripts, fonts or images from an unlisted CDN.
     *  3. Navigations: shared hosting blocks before any allowlist, because
     *     sites.google.com, storage.googleapis.com and the other page hosts sit under
     *     domains that other tables allow and must still lose their page; then
     *     essentials allow (.gov, .gov.eg, Egyptian banks and utilities); then the
     *     allowlist; then the known table; then a stored allow; everything else is
     *     default-deny.
     */
    fun isSuspect(host: String): Boolean = adultSuspect?.matches(host) == true

    /**
     * The address alone says adult content. This is decided on the name, so it runs before
     * any pass: a page opened with the password does not carry a name-matched address in
     * with it, and there is no row anywhere that grants one.
     */
    fun nameMatched(host: String): Boolean =
        !nameRuleAllow.matches(host) && AdultNameRule.hit(host, terms) != null

    fun decide(host: String, isTopLevel: Boolean, userAllowed: Boolean = false): Decision {
        if (hardBlocked(host)) return Decision.BLOCK
        // The generated-label rule is asked only about a host nothing else knows, so a service
        // that hands out random subdomains under its own listed domain is never touched.
        if (!explicitlyAllowed(host, false) && RandomSubdomainRule.hit(host) != null) return Decision.BLOCK
        // A bait word in front of a stranger's domain. Asked about a host nothing else knows,
        // so a real service on its own listed domain is never touched.
        if (!explicitlyAllowed(host, false) &&
            (BaitWordRule.hit(host) != null || BaitWordRule.hitRegistrable(host) != null)
        ) return Decision.BLOCK
        // One adult list flagging a site is a decision, not a setting: a stored allow does
        // not open it, and nothing on the block page can make one. The password gives a
        // short pass that is never written down.
        // Mechanism before every allowlist: a page host is never a page, whatever the
        // allowlist or the essentials say about the domain above it. Asked about the
        // navigation only; a script, font or image from the same host still loads.
        if (isTopLevel && sharedHosting.matches(host)) return Decision.BLOCK
        if (isTopLevel && isAdultPlatform(host)) return Decision.BLOCK
        if (isTopLevel && isDating(host)) return Decision.BLOCK
        if (isTopLevel && isRandomChat(host)) return Decision.BLOCK
        if (isSuspect(host)) return Decision.BLOCK
        if (nameMatched(host)) return Decision.BLOCK
        if (!isTopLevel) return Decision.ALLOW
        if (essentials.matches(host)) return Decision.ALLOW
        if (arabCctl.matches(host)) return Decision.ALLOW
        if (allow.matches(host)) return Decision.ALLOW
        // The popularity layer: it decides only the default, and it sits below every class
        // above. Shared hosting has already answered BLOCK by the time this runs, so a
        // known site on a platform that hands out subdomains does not open the space.
        if (known?.matches(host) == true) return Decision.ALLOW
        // His own allow, and an allow the detector wrote, are asked here and not earlier: a
        // stored allow opens a site on no list, and it does not open a host that shared
        // hosting or any class above has already closed.
        if (userAllowed) return Decision.ALLOW
        return Decision.BLOCK
    }

    /**
     * On the allowlist, or in one of the two tables that grant without the allowlist, or
     * allowed by hand. Says nothing about the hard block, which is checked before it
     * everywhere: this is the question the subresource rule and the page inspector ask.
     */
    private val ads: HashTable? = adsFile?.let { HashTable(it) }
    private val known = knownFile?.let { HashTable(it) }
    private val adultPlatform = adultPlatformFile?.let { HashTable(it) }
    private val dating = datingFile?.let { HashTable(it) }
    private val randomChat = randomChatFile?.let { HashTable(it) }

    /**
     * True when this host is on the ad list. Only ever asked about a subresource: a host that
     * is essential, or that the allowlist carries, is not an ad for our purposes whatever the
     * public list says.
     */
    fun adsBlocked(host: String): Boolean {
        val table = ads ?: return false
        if (essentials.matches(host)) return false
        if (explicitlyAllowed(host, false)) return false
        return table.matches(host)
    }

    fun explicitlyAllowed(host: String, userAllowed: Boolean = false): Boolean =
        essentials.matches(host) || arabCctl.matches(host) || allow.matches(host) || userAllowed

    /**
     * The block classes alone, with no default deny.
     *
     * This is what the phone-wide tunnel asks. [navigationDecision] ends in NOT_LISTED for any
     * host the allowlist does not carry, which is right for the browser because it can show a
     * password gate. A tunnel has no gate: asking it the navigation question refused every host
     * on the phone and left the whole device with no internet, which is exactly what build 284
     * did the moment the filter came on.
     */
    fun classBlocked(host: String): Boolean {
        if (host.isEmpty()) return true
        if (hardBlocked(host)) return true
        if (!explicitlyAllowed(host, false) && RandomSubdomainRule.hit(host) != null) return true
        if (!explicitlyAllowed(host, false) &&
            (BaitWordRule.hit(host) != null || BaitWordRule.hitRegistrable(host) != null)
        ) return true
        if (sharedHosting.matches(host)) return true
        if (isAdultPlatform(host)) return true
        if (isDating(host)) return true
        if (isRandomChat(host)) return true
        if (isSuspect(host)) return true
        if (nameMatched(host)) return true
        return false
    }

    /** Same order as [decide], but says why. */
    fun navigationDecision(host: String, userAllowed: Boolean = false): NavBlockReason {
        if (hardBlocked(host)) return NavBlockReason.HARD_BLOCKED
        if (!explicitlyAllowed(host, false) && RandomSubdomainRule.hit(host) != null) {
            return NavBlockReason.RANDOM_SUBDOMAIN
        }
        if (!explicitlyAllowed(host, false) &&
            (BaitWordRule.hit(host) != null || BaitWordRule.hitRegistrable(host) != null)
        ) {
            return NavBlockReason.BAIT_WORD
        }
        // Mechanism before every allowlist. A page host is never a page, whatever the
        // allowlist or the essentials say about the domain above it.
        if (sharedHosting.matches(host)) return NavBlockReason.SHARED_HOSTING
        if (isAdultPlatform(host)) return NavBlockReason.ADULT_PLATFORM
        if (isDating(host)) return NavBlockReason.DATING
        if (isRandomChat(host)) return NavBlockReason.RANDOM_CHAT
        if (isSuspect(host)) return NavBlockReason.ADULT_SUSPECT
        if (nameMatched(host)) return NavBlockReason.ADULT_NAME
        if (essentials.matches(host)) return NavBlockReason.NONE
        if (arabCctl.matches(host)) return NavBlockReason.NONE
        if (allow.matches(host)) return NavBlockReason.NONE
        if (known?.matches(host) == true) return NavBlockReason.NONE
        // A stored allow, asked after every class that must not yield to it. Shared hosting
        // and the hard classes have already answered by the time this line runs.
        if (userAllowed) return NavBlockReason.NONE
        return NavBlockReason.NOT_LISTED
    }
}

/**
 * The adult name rule: the host name itself says what the site is.
 *
 * It runs on every request, before the subresource pass, so an allowed page cannot
 * pull a name-matched host in as an image. Terms of five characters or more are matched
 * against the host with its punctuation removed ("porn" hits "my-porn-site"), shorter
 * ones only as a whole label ("sex" hits "sex.com" but not "sussex.com"). Terms with a
 * space or Arabic letters belong to the page text rule, not to a host name, and are skipped.
 */
object AdultNameRule {

    fun hit(host: String, terms: List<String>): String? {
        val lower = host.lowercase().trimEnd('.')
        if (lower.isEmpty()) return null
        val blob = lower.replace(Regex("[^a-z0-9]+"), "")
        var tokens: Set<String>? = null
        for (term in terms) {
            if (term.isEmpty()) continue
            if (term.contains(' ') || term.any { it in '\u0600'..'\u06ff' }) continue
            if (term.length >= 5) {
                if (blob.contains(term)) return term
            } else {
                if (tokens == null) tokens = lower.split('.', '-', '_').toSet()
                if (term in tokens) return term
            }
        }
        return null
    }
}
