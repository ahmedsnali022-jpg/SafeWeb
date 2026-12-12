package com.safeweb.browser.policy

/**
 * Which actions ask for the password, decided once.
 *
 * The rule is his: an action that opens something, allows it, unblocks it, removes a block or
 * shortens the wait asks for the password. An action that only closes, cancels or removes a
 * permission asks for nothing, because a password on a step that makes the browser stricter is
 * a password in the wrong place, and it teaches him to type it without reading.
 *
 * This table is the statement of the rule. A row added to Protection or the browser menu has to
 * land on one side of it, and the test next to it fails when the two sides stop matching what
 * the screens actually do.
 */
object GateRule {

    /** Everything a screen can do to the policy. */
    enum class Action {
        // Opens, so it asks.
        OPEN_WITH_PASSWORD,
        REMOVE_OWN_BLOCK,
        SHORTEN_WAIT,
        // Closes, so it does not ask.
        BLOCK_SITE,
        CANCEL_WAIT,
        ADD_BLOCKED_WORD,
        REMOVE_ALLOWED_HOST,
    }

    fun requiresPassword(action: Action): Boolean = when (action) {
        Action.OPEN_WITH_PASSWORD,
        Action.REMOVE_OWN_BLOCK,
        Action.SHORTEN_WAIT -> true

        Action.BLOCK_SITE,
        Action.CANCEL_WAIT,
        Action.ADD_BLOCKED_WORD,
        Action.REMOVE_ALLOWED_HOST -> false
    }
}
