package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The bait shape, and the cases that must not be read as it. Whether a legit host is saved is
 * the caller's job: the allowlist, the essentials and the vetted namespaces are asked first,
 * so classroom.google.com and help.github.com never reach this rule.
 */
class BaitWordRuleTest {

    private val corpus = listOf(
        "education.lotossutra.at",
        "help.linkeducationproject.org",
    )

    private val invented = listOf(
        "unblocked.somewhere-random.net",
        "games.plumber-site.example",
        "exams.lotossutra.at",
        "school.fourteen-digits.example",
        "portal.unknown-business.example",
    )

    /** The word is the site's own name, or there is no word stacked on top. */
    private val notBait = listOf(
        "education.com",
        "school.schoolofmath.example",
        "www.example.com",
        "mail.example.com",
        "docs.example.com",
        "news.example.com",
        "chat.example.com",
        "helpdesk.example.com",
        "education-ministry.example",
    )

    @Test
    fun theCorpusIsNamed() {
        for (host in corpus) {
            assertEquals(host, host.substringBefore('.'), BaitWordRule.hit(host))
        }
    }

    @Test
    fun theShapeIsNamed() {
        for (host in invented) {
            assertEquals(host, host.substringBefore('.'), BaitWordRule.hit(host))
        }
    }

    @Test
    fun namesAreNotBait() {
        for (host in notBait) assertNull(host, BaitWordRule.hit(host))
    }
}
