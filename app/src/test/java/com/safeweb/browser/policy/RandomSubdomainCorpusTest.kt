package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The live corpus: a video posted 2026-12-12 carrying forty hosts that were working that day.
 * Every line here was a working bypass at some point, so this file is the regression suite for
 * the generated-label rule. A change that lets one of these back through has to fail here.
 */
class RandomSubdomainCorpusTest {

    /** Generated label on a domain nobody vetted: the rule has to name the label. */
    private val generated = listOf(
        "d7ratey8s7.verandahotels.com",
        "e0pnwikc9j.psychology48.com",
        "eglgf34oqk.brianneburnell.com",
        "fdi6qjze47.hjshop.net",
        "gbz0dtl907.hjshop.net",
        "guvjzg1lgd.kandco.com.au",
        "h6cnyqpprm.rat.si",
        "kiw3n0nyx2.lotossutra.at",
        "n8ld2g1oyg.hotelconsuladoinn.com",
        "obfhysdi6g.beerporn.org",
        "ow1q6tu06p.rodzinnawiez.pl",
        "pkrao7dxx1.michiganbowling.com",
        "sqmzr0b43c.sanjevdhakal.com.np",
        "tzbhumlbqj.montanapetroleum.org",
        "u0b6ffuo47.kandco.com.au",
        "ug6yo8ajzy.montanapetroleum.org",
        "z0o5ngkrpd.michiganbowling.com",
        "z6ofyqwbgd.nosdisparus.com",
        "7gh1v8xdn.dailey1.net",
    )

    /** A chosen word in front of an unknown domain. The rule does not read these; default deny does. */
    private val fixedLabel = listOf(
        "bull.neutronfreight.com.au",
        "bull.quevo.com.br",
        "bull.techmaxasia.com",
    )

    /** Plain unknown domains. Default deny closes them; this rule must not claim them. */
    private val unknownOnly = listOf(
        "education.lotossutra.at",
        "help.linkeducationproject.org",
        "cdn.jsdmirror.com",
        "fitnessmbh.asia",
        "five27.asia",
        "free-net.asia",
    )

    /** Sites he uses. Nothing here may ever be named a generated label. */
    private val legitimate = listOf(
        "ixl.com",
        "classroom.google.com",
        "www.google.com",
        "mail.google.com",
        "drive.google.com",
        "www.youtube.com",
        "m.facebook.com",
        "web.whatsapp.com",
        "www.youm7.com",
        "www.amazon.eg",
        "www.linkedin.com",
        "github.com",
        "stackoverflow.com",
        "en.wikipedia.org",
        "chatgpt.com",
        "www.microsoft.com",
        "outlook.office.com",
        "www.instagram.com",
        "www.tiktok.com",
        "edition.cnn.com",
        "www.bbc.com",
        "www.bbc.co.uk",
        "www.filgoal.com",
        "www.yallakora.com",
        "www.masrawy.com",
        "www.elwatannews.com",
        "www.nbe.com.eg",
        "www.vodafone.com.eg",
        "myaccount.google.com",
        "shop2024.example.com",
    )

    @Test
    fun everyGeneratedLabelInTheCorpusIsCaught() {
        val missed = generated.filter { RandomSubdomainRule.hit(it) == null }
        assertEquals("the rule let these through: $missed", 0, missed.size)
    }

    @Test
    fun theCorpusCountsAsNineteen() {
        assertEquals(19, generated.count { RandomSubdomainRule.hit(it) != null })
    }

    @Test
    fun chosenWordsAreNotCalledGenerated() {
        for (host in fixedLabel) assertNull(host, RandomSubdomainRule.hit(host))
    }

    @Test
    fun plainUnknownDomainsAreNotCalledGenerated() {
        for (host in unknownOnly) assertNull(host, RandomSubdomainRule.hit(host))
    }

    @Test
    fun realSitesAreNeverCalledGenerated() {
        for (host in legitimate) assertNull(host, RandomSubdomainRule.hit(host))
    }

    @Test
    fun theLabelItselfIsWhatComesBack() {
        assertEquals("pkrao7dxx1", RandomSubdomainRule.hit("pkrao7dxx1.michiganbowling.com"))
        assertNotNull(RandomSubdomainRule.hit("7gh1v8xdn.dailey1.net"))
    }
}
