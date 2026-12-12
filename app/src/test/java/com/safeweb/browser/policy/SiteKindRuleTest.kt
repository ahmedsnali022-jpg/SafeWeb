package com.safeweb.browser.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The detector needs two independent signals. A type alone is what any page can write, so it
 * must never be enough, and the cases below pin that down in both directions.
 */
class SiteKindRuleTest {

    private fun verdict(
        types: List<String>,
        links: List<String> = emptyList(),
        siteName: String = "",
        title: String = "",
    ) = PageInspector.Verdict(
        url = "https://example.org/",
        textLength = 900,
        scriptHosts = emptyList(),
        frameHosts = emptyList(),
        canvasCount = 0,
        paintedRatio = 0.0,
        formCount = 1,
        title = title,
        siteName = siteName,
        schemaTypes = types,
        vettedLinks = links,
    )

    @Test
    fun aHospitalThatLinksToAGovernmentHostQualifies() {
        assertTrue(
            SiteKindRule.publicService(
                verdict(listOf("https://schema.org/Hospital"), listOf("www.mohp.gov.eg")),
                "magdi-hospital.org",
                // Stated here rather than loaded: a unit test has no asset table, and the point
                // of this case is the link route, not where the namespaces come from.
                namespaces = setOf("gov.eg", "gov", "edu.eg"),
            ),
        )
    }

    @Test
    fun aUniversityThatNamesItselfQualifies() {
        assertTrue(
            SiteKindRule.publicService(
                verdict(listOf("CollegeOrUniversity"), siteName = "Delta University"),
                "deltauniversity.edu.eg.example.org",
            ),
        )
    }

    @Test
    fun aTypeAloneIsNeverEnough() {
        assertFalse(
            SiteKindRule.publicService(
                verdict(listOf("Hospital", "MedicalOrganization"), siteName = "Welcome", title = "Sign in"),
                "thin.example",
            ),
        )
    }

    @Test
    fun aGovernmentLinkWithoutATypeIsNeverEnough() {
        assertFalse(
            SiteKindRule.publicService(verdict(emptyList(), listOf("www.mohp.gov.eg")), "thin.example"),
        )
    }

    @Test
    fun anOrdinarySiteIsNotAPublicService() {
        assertFalse(
            SiteKindRule.publicService(
                verdict(listOf("WebSite", "Organization"), listOf("www.google.com"), siteName = "Example"),
                "example.com",
            ),
        )
    }

    @Test
    fun aForgerIsCaughtOnlyByTheOtherRules() {
        // Documented on purpose: the detector can be satisfied by a forger. The shape, globals
        // and object-storage rules are what stand between him and this page, and the allow is
        // written down where he can remove it.
        assertTrue(
            SiteKindRule.publicService(
                verdict(listOf("School"), siteName = "Lotossutra School"),
                "education.lotossutra.at",
            ),
        )
    }

    /**
     * The suffix walk, with hostile examples. A match needs the host's own dot boundary, and a
     * path that merely ends in a vetted name is not a vetted host.
     */
    @Test
    fun theNamespaceMatchNeedsADotBoundary() {
        val ns = setOf("gov", "gov.eg", "ac.uk")
        assertTrue(SiteKindRule.linkIsVetted("https://health.gov/", ns))
        assertTrue(SiteKindRule.linkIsVetted("https://www.health.gov.eg/ar", ns))
        assertTrue(SiteKindRule.linkIsVetted("https://www.ox.ac.uk/", ns))
        assertFalse(SiteKindRule.linkIsVetted("https://notgov.example/", ns))
        assertFalse(SiteKindRule.linkIsVetted("https://gov.example.com/", ns))
        assertFalse(SiteKindRule.linkIsVetted("https://myac.uk.example/", ns))
        assertFalse(SiteKindRule.linkIsVetted("https://evil.example/redirect.gov", ns))
        assertFalse(SiteKindRule.linkIsVetted("https://evil.example/?next=gov.eg", ns))
        assertFalse(SiteKindRule.linkIsVetted("/redirect.gov", ns))
    }

    /**
     * The one signal a page cannot write. A page that says it is a school on a host nobody
     * knows stays closed, whatever it declares about itself.
     */
    @Test
    fun aPageClaimingToBeASchoolDoesNotMakeItsHostVetted() {
        val namespaces = setOf("edu.eg", "gov.eg", "edu")
        assertFalse(SiteKindRule.hostIsVetted("fake-school.example", namespaces))
        assertFalse(SiteKindRule.hostIsVetted("school.example.com", namespaces))
        assertFalse(SiteKindRule.hostIsVetted("", namespaces))
    }

    @Test
    fun aHostUnderAVettedNamespaceOpens() {
        val namespaces = setOf("edu.eg", "gov.eg")
        assertTrue(SiteKindRule.hostIsVetted("www.alexu.edu.eg", namespaces))
        assertTrue(SiteKindRule.hostIsVetted("edu.eg", namespaces))
        assertTrue(SiteKindRule.hostIsVetted("WWW.AlexU.EDU.EG.", namespaces))
        // The dot boundary: a domain that merely ends in the letters is not under the namespace.
        assertFalse(SiteKindRule.hostIsVetted("notedu.eg", namespaces))
    }
}
