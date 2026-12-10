package com.safeweb.browser.policy

import android.app.Activity

/**
 * The "ask an AI to judge this page" route out of the block page.
 *
 * Nothing implements it yet, so tapping it says so and nothing unlocks. When the check
 * exists, set [provider] at startup; a positive verdict grants the same short pass a
 * password does, and a negative one leaves the page blocked. The block page already
 * sends the host and URL, and [PolicyGate.Command.Unlock.Kind.AI] already routes here.
 */
object AiUnlock {

    fun interface Provider {
        fun request(activity: Activity, host: String, url: String, onVerdict: (Boolean) -> Unit)
    }

    @Volatile
    var provider: Provider? = null
}
