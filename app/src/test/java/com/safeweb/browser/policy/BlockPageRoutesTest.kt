package com.safeweb.browser.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The seam where a permanent class could quietly gain a timer.
 *
 * For every hard class the page must offer no password and no countdown: go back only. For the
 * one page that is allowed both, the not-listed page, both routes are offered. This test is
 * worth more than the feature it guards.
 */
class BlockPageRoutesTest {

    private val hardClasses = listOf(
        NavBlockReason.HARD_BLOCKED,
        NavBlockReason.ADULT_NAME,
        NavBlockReason.ADULT_SUSPECT,
        NavBlockReason.SHARED_HOSTING,
        NavBlockReason.PROXY,
        NavBlockReason.SHELL,
        NavBlockReason.OBJECT_STORAGE,
        NavBlockReason.BAIT_WORD,
        NavBlockReason.RANDOM_SUBDOMAIN,
        NavBlockReason.WORD,
        NavBlockReason.SCHEME,
    )

    private fun page(
        reason: NavBlockReason,
        countdownMs: Long = 0L,
        waitDays: Int = 0,
        hasPassword: Boolean = true,
    ): String = BlockPage.html(
        host = "example.test",
        url = "https://example.test/",
        reason = reason,
        countdownMs = countdownMs,
        hasPassword = hasPassword,
        tampered = false,
        waitDays = waitDays,
    )

    @Test
    fun everyHardClassOffersNoPasswordAndNoTimer() {
        for (reason in hardClasses) {
            val html = page(reason, countdownMs = 600_000L, waitDays = 14)
            // Matched on the rendered link and the rendered div, not on bare tokens: every page
            // carries the countdown script, and that script names sw-wait whether or not a timer
            // was drawn. The looser match tested the script, not the page.
            assertFalse("$reason offered a password", html.contains("unlock?cmd=password"))
            assertFalse("$reason offered the suspect pass", html.contains("unlock?cmd=pass&"))
            assertFalse("$reason offered the countdown", html.contains("unlock?cmd=wait"))
            assertFalse("$reason rendered a timer", html.contains("id=\"sw-wait\""))
        }
    }

    @Test
    fun theNotListedPageOffersBothRoutes() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 14)
        assertTrue("no password route", html.contains("cmd=password"))
        assertTrue("no countdown route", html.contains("cmd=wait"))
    }

    @Test
    fun aRunningCountdownIsShownAndCannotBeStartedTwice() {
        val html = page(NavBlockReason.NOT_LISTED, countdownMs = 600_000L, waitDays = 14)
        assertTrue("the time left is not shown", html.contains("id=\"sw-wait\""))
        assertFalse("the countdown can be started again", html.contains("unlock?cmd=wait"))
    }

    /** The three states of the not-listed page: a period, a password, both, neither. */
    @Test
    fun aPeriodWithoutAPasswordOffersTheWaitAndNotAPassword() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 30, hasPassword = false)
        assertTrue("no wait route", html.contains("unlock?cmd=wait"))
        assertFalse("offered a password route there is no password for", html.contains("unlock?cmd=password"))
        assertTrue("does not say the period", html.contains("30 days"))
        assertFalse("still describes a password route", html.contains("Enter the password"))
    }

    @Test
    fun aPasswordWithAPeriodOffersBoth() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 30, hasPassword = true)
        assertTrue("no password route", html.contains("unlock?cmd=password"))
        assertTrue("no wait route", html.contains("unlock?cmd=wait"))
    }

    @Test
    fun neitherOffersNeitherAndSaysWhereToSetThem() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 0, hasPassword = false)
        assertFalse("offered a password route", html.contains("unlock?cmd=password"))
        assertFalse("offered a wait route", html.contains("unlock?cmd=wait"))
        assertTrue("does not say where to set one", html.contains("Parental controls"))
    }

    /** One route that opens it, the wait, block, check again, back. Nothing that duplicates. */
    @Test
    fun theNotListedPageOffersOneWayInAndNothingThatRepeatsIt() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 30, hasPassword = true)
        assertTrue("no password route", html.contains("unlock?cmd=password"))
        assertFalse(
            "offers allow-for-ever as well, which the password route already does",
            html.contains("unlock?cmd=allow"),
        )
        assertTrue("no wait route", html.contains("unlock?cmd=wait"))
        assertTrue("no permanent block", html.contains("unlock?cmd=block"))
        assertTrue("no check again", html.contains("unlock?cmd=review"))
        assertTrue("no way back", html.contains("safeweb://back"))
    }
}
