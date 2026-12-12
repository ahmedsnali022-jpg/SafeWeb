package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The name families, in both directions. A hit never opens a page on its own: it only lets the
 * page load behind the cover, where the inspector decides. These cases pin the reading, not the
 * decision.
 */
class NameAdmitRuleTest {

    @Test
    fun theExamPrepSitesHeNamedAreRead() {
        assertEquals("usmle", NameAdmitRule.hit("usmlepreps.com"))
        assertEquals("usmle", NameAdmitRule.hit("www.usmle-preps.com"))
        assertEquals("medical", NameAdmitRule.hit("medicalexamprep.org"))
        assertEquals("math", NameAdmitRule.hit("mathgenius.example"))
        assertEquals("nursing", NameAdmitRule.hit("nursing-tutor.example"))
        assertEquals("school", NameAdmitRule.hit("school.example.com"))
    }

    @Test
    fun anOrdinaryNameIsNotRead() {
        // "example" contains "exam", which is exactly why "exam" is not read when it is fused.
        assertNull(NameAdmitRule.hit("example.com"))
        // A word inside a longer word is not that word, unless it is one of the long ones the
        // rule looks for deliberately.
        assertNull(NameAdmitRule.hit("sussex.com"))
        // A word fused into an ordinary one is not read, unless it is on the short list.
        assertNull(NameAdmitRule.hit("media.example"))
        assertNull(NameAdmitRule.hit("medium.example"))
        assertNull(NameAdmitRule.hit(""))
    }
}
