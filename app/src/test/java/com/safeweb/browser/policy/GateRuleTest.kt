package com.safeweb.browser.policy

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule as an assertion: closing is free, opening is not. If someone later puts the password
 * back on a block action, or takes it off an open action, this fails.
 */
class GateRuleTest {

    @Test
    fun closingAsksForNothing() {
        assertFalse(GateRule.requiresPassword(GateRule.Action.BLOCK_SITE))
        assertFalse(GateRule.requiresPassword(GateRule.Action.CANCEL_WAIT))
        assertFalse(GateRule.requiresPassword(GateRule.Action.ADD_BLOCKED_WORD))
        assertFalse(GateRule.requiresPassword(GateRule.Action.REMOVE_ALLOWED_HOST))
    }

    @Test
    fun openingAsksForThePassword() {
        assertTrue(GateRule.requiresPassword(GateRule.Action.OPEN_WITH_PASSWORD))
        assertTrue(GateRule.requiresPassword(GateRule.Action.REMOVE_OWN_BLOCK))
        assertTrue(GateRule.requiresPassword(GateRule.Action.SHORTEN_WAIT))
    }
}
