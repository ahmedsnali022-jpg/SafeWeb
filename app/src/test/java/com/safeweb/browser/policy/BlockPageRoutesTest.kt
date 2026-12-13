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

    /**
     * The three states of the not-listed page, as he stated the rule: the password route exists
     * only when a password exists. When there is none the page says where to set one instead of
     * offering a button that only leads to the settings screen.
     */
    @Test
    fun aPeriodWithoutAPasswordOffersTheWaitAndNoPasswordRoute() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 30, hasPassword = false)
        assertTrue("no wait route", html.contains("unlock?cmd=wait"))
        assertTrue("no permanent block", html.contains("unlock?cmd=block"))
        assertFalse("offered check-again, which does nothing he can use", html.contains("unlock?cmd=review"))
        assertTrue("no way back", html.contains("safeweb://back"))
        assertFalse("offered a password route with no password set", html.contains("unlock?cmd=password"))
        assertFalse("offered allow-for-ever", html.contains("unlock?cmd=allow"))
        assertTrue("does not say the period", html.contains("30 days"))
        assertTrue("does not say where to set a password", html.contains("Parental controls"))
    }

    @Test
    fun aPasswordWithAPeriodOffersThePasswordAndTheWait() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 30, hasPassword = true)
        assertTrue("no password route", html.contains("unlock?cmd=password"))
        assertTrue("no wait route", html.contains("unlock?cmd=wait"))
        assertTrue("no permanent block", html.contains("unlock?cmd=block"))
        assertFalse("offered check-again, which does nothing he can use", html.contains("unlock?cmd=review"))
        assertTrue("no way back", html.contains("safeweb://back"))
        assertFalse("offered allow-for-ever", html.contains("unlock?cmd=allow"))
    }

    @Test
    fun neitherOffersNeitherAndSaysWhereToSetThem() {
        val html = page(NavBlockReason.NOT_LISTED, waitDays = 0, hasPassword = false)
        assertFalse("offered a password route", html.contains("unlock?cmd=password"))
        assertFalse("offered a wait route", html.contains("unlock?cmd=wait"))
        assertTrue("no permanent block", html.contains("unlock?cmd=block"))
        assertFalse("offered check-again, which does nothing he can use", html.contains("unlock?cmd=review"))
        assertTrue("no way back", html.contains("safeweb://back"))
        assertTrue("does not say where to set one", html.contains("Parental controls"))
    }

    /**
     * No page the app draws may carry a route that loads the site it is refusing. The card that
     * used to sit over a page offered "Why" as a link to the refused URL, and tapping it loaded
     * the site with no gate check, which is the bypass he found on 2026-12-12.
     */
    @Test
    fun noBlockPageCarriesARouteThatLoadsTheSite() {
        for (reason in hardClasses + NavBlockReason.NOT_LISTED) {
            val html = page(reason, waitDays = 14)
            assertFalse("$reason still offers a details route", html.contains("safeweb://details"))
            assertFalse("$reason still offers a dismiss route", html.contains("safeweb://dismiss"))
        }
    }

    /**
     * The overlay is the same page drawn over the page he is reading, so it must carry the same
     * routes and the same refusal: no route that loads a URL, and the password route only when
     * there is a password to ask for.
     */
    @Test
    fun theOverlayCarriesTheSameRoutesAndNothingThatLoads() {
        val withPassword = BlockPage.overlayJs(
            host = "example.test",
            url = "https://example.test/page",
            reason = NavBlockReason.NOT_LISTED,
            hasPassword = true,
            tampered = false,
            waitDays = 7,
        )
        assertTrue(withPassword.contains("safeweb://unlock?cmd=password"))
        // Its Go back dismisses the card: the page under it was never navigated away from, so
        // the overlay must not carry a route that would step back off it.
        assertTrue(withPassword.contains("safeweb://dismiss"))
        assertFalse(withPassword.contains("safeweb://back"))
        assertFalse(withPassword.contains("safeweb://details"))

        val withoutPassword = BlockPage.overlayJs(
            host = "example.test",
            url = "https://example.test/page",
            reason = NavBlockReason.NOT_LISTED,
            hasPassword = false,
            tampered = false,
            waitDays = 7,
        )
        assertFalse(withoutPassword.contains("cmd=password"))
    }
}
