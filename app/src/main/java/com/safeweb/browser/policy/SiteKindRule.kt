package com.safeweb.browser.policy

import java.util.Locale

/**
 * What kind of site a page is, for the one case default deny leaves open: a hospital, a
 * school or a government body on a domain nobody has heard of.
 *
 * The signals a page can offer are cheap to fake, so no single one is enough. Two independent
 * signals are required:
 *  1. a recognised schema.org type, in JSON-LD or in microdata, and
 *  2. either a same-page link to a vetted namespace (a government or university host) or the
 *     page naming itself after its own domain.
 *
 * What this stops and what it does not: a page that puts one type in its head gets nothing.
 * A page that fakes a type and links to a government site still gets through, which is why the
 * page also has to survive the shape rule, the globals rule and the object-storage rule before
 * this is asked at all, and why the verdict is written down where he can see and remove it.
 * The honest ceiling is that a determined forger on a fresh domain can pass; the cost of the
 * opposite mistake is a hospital page closed forever, and that is the trade the policy makes.
 */
object SiteKindRule {

    /** The types a public-service page declares about itself. */
    /** Labels that say nothing about who the site is. */
    private val GENERIC_LABELS = setOf(
        "www", "www2", "web", "site", "portal", "home", "index", "login",
        "gov", "edu", "com", "net", "org", "info",
    )

    private val TYPES = setOf(
        "hospital",
        "medicalorganization",
        "medicalclinic",
        "medicalwebpage",
        "physician",
        "diagnosticlab",
        "pharmacy",
        "collegeoruniversity",
        "university",
        "school",
        "educationalorganization",
        "elementaryschool",
        "highschool",
        "middleschool",
        "preschool",
        "governmentorganization",
        "governmentoffice",
        "governmentbuilding",
        "library",
        "researchorganization",
        "emergencyorganization",
        // Religious sites. schema.org has no single clean type for a place of worship, so the
        // set carries PlaceOfWorship and its concrete subtypes plus the organisation type.
        "placeofworship",
        "church",
        "cathedral",
        "mosque",
        "synagogue",
        "buddhisttemple",
        "hindutemple",
        "religiousorganization",
        "religiousplace",
        // Money and telecom. A false block here costs him money, so the types are explicit
        // rather than left inside "services". schema.org has no telecom type at all: those
        // hosts are carried by the essentials table and the seed, not by this rule.
        "bankorcreditunion",
        "financialservice",
        "financialproduct",
        "paymentservice",
        "depositaccount",
        "loanorcredit",
        "creditcard",
        "moneytransfer",
        "currencyconversionservice",
        "automatedtellermachine",
        // Travel: an airline sells a seat for money, and a false block there costs a trip.
        "airline",
        "flight",
        "airport",
        "trainstation",
        "busstation",
        "taxistand",
    )

    /**
     * The namespaces whose registry checks who it gives a name to, read from the shipped list
     * (assets/policy/vetted-namespaces.txt, 262 suffixes across 185 countries and territories).
     * The list is data, not code: adding a country is an asset change, not a code change.
     */
    @Volatile
    private var vetted: Set<String>? = null

    /** What the list held before it was loaded, so the first page is never judged on nothing. */
    private val BUILT_IN = setOf(
        "gov", "mil", "edu", "gov.uk", "ac.uk", "sch.uk", "edu.au",
        "gov.eg", "edu.eg", "ac.eg", "sci.eg", "mil.eg",
    )

    /** Read once per process, at startup, next to the tables. Failure keeps the built-in set. */
    fun load(context: android.content.Context) {
        val loaded = runCatching {
            context.assets.open("policy/vetted-namespaces.txt").bufferedReader().useLines { lines ->
                lines.map { it.substringBefore('#').trim() }
                    .filter { it.isNotEmpty() }
                    .map { it.substringBefore('\t').trim().lowercase(Locale.US).removePrefix(".") }
                    .filter { it.isNotEmpty() }
                    .toSet()
            }
        }.getOrNull()
        if (!loaded.isNullOrEmpty()) vetted = loaded
    }

    fun vettedNamespaces(): Set<String> = vetted ?: BUILT_IN

    /**
     * True when the link's own host sits under a vetted namespace.
     *
     * The host is parsed out first, and the match needs a dot boundary, because the cheap
     * version of this check - "does the link end with .gov" - is wrong twice: it matches a path
     * that ends in .gov on an unrelated host, and it matches notgov.example against a bare gov
     * suffix. Both are tested.
     */
    /**
     * Whether the host itself is under a vetted namespace, with the dot boundary.
     *
     * This is the only signal a page cannot fake, because the list is ours: a registry vetted who
     * gets a name like gov.eg or edu.eg. Everything else the kind rule reads (the schema type, the
     * title, the site naming itself) is content the site controls, so it may describe a page but
     * it must never be what opens one.
     */
    fun hostIsVetted(host: String, namespaces: Set<String> = vettedNamespaces()): Boolean {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return false
        return namespaces.any { ns -> h == ns || h.endsWith(".$ns") }
    }

    fun linkIsVetted(link: String, namespaces: Set<String> = vettedNamespaces()): Boolean {
        // A bare host is accepted as well as a full address: the inspector can hand over either,
        // and a link written without a scheme has no URI host to read.
        val host = runCatching { java.net.URI(link).host }.getOrNull()?.lowercase(Locale.US)?.trimEnd('.')
            ?: link.trim().lowercase(Locale.US)
                .substringAfter("//")
                .substringBefore('/')
                .substringBefore('?')
                .trimEnd('.')
        if (host.isEmpty()) return false
        return namespaces.any { ns -> host == ns || host.endsWith(".$ns") }
    }

    /** True only when two independent signals agree. */
    fun publicService(
        verdict: PageInspector.Verdict,
        host: String,
        namespaces: Set<String> = vettedNamespaces(),
    ): Boolean {
        if (verdict.schemaTypes.isEmpty()) return false
        val type = verdict.schemaTypes
            .map { it.substringAfterLast('/').substringAfterLast('#').lowercase(Locale.US).trim() }
            .firstOrNull { it in TYPES }
            ?: return false
        if (type.isEmpty()) return false
        if (verdict.vettedLinks.any { linkIsVetted(it, namespaces) }) return true
        // The second route: the page names itself after its own domain, which a throwaway
        // proxy front has no reason to do.
        // Every label, not just the leftmost: a real site is usually www.<name>.<tld>, and
        // taking the leftmost label meant the naming route never fired for a www host.
        val labels = host.lowercase(Locale.US).trimEnd('.').split('.')
            .map { it.replace("-", "").replace("_", "") }
            .filter { it.length >= 4 && it !in GENERIC_LABELS }
        if (labels.isEmpty()) return false
        val named = (verdict.siteName + " " + verdict.title)
            .lowercase(Locale.US)
            .replace(" ", "")
            .replace("-", "")
        return labels.any { named.contains(it) }
    }
}
