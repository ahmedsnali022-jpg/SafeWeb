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

    private val VETTED_SUFFIXES = listOf(".gov", ".edu", ".gov.eg", ".edu.eg", ".ac.eg", ".sci.eg", ".mil.eg")

    /** True only when two independent signals agree. */
    fun publicService(verdict: PageInspector.Verdict, host: String): Boolean {
        if (verdict.schemaTypes.isEmpty()) return false
        val type = verdict.schemaTypes
            .map { it.substringAfterLast('/').substringAfterLast('#').lowercase(Locale.US).trim() }
            .firstOrNull { it in TYPES }
            ?: return false
        if (type.isEmpty()) return false
        if (verdict.vettedLinks.any { link -> VETTED_SUFFIXES.any { link.endsWith(it) } }) return true
        // The second route: the page names itself after its own domain, which a throwaway
        // proxy front has no reason to do.
        val label = host.lowercase(Locale.US).trimEnd('.').split('.').firstOrNull()
            ?.replace("-", "")?.replace("_", "") ?: return false
        if (label.length < 4) return false
        val named = (verdict.siteName + " " + verdict.title)
            .lowercase(Locale.US)
            .replace(" ", "")
            .replace("-", "")
        return named.contains(label)
    }
}
