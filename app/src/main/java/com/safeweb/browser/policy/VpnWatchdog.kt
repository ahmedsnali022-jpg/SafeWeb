package com.safeweb.browser.policy

/**
 * The rule the heartbeat follows, kept out of the service so it can be tested without a phone.
 *
 * The native pump cannot watch itself, so the service asks it once a second whether it is still
 * running. This is what the answer means: alive, keep going; dead the first time, restart once;
 * dead again, stop and say so. A service that restarts itself forever would be a phone that
 * quietly has no filter and no way to tell.
 */
object VpnWatchdog {

    enum class Action { CONTINUE, RESTART, GIVE_UP }

    fun next(alive: Boolean, restarts: Int): Action = when {
        alive -> Action.CONTINUE
        restarts < 1 -> Action.RESTART
        else -> Action.GIVE_UP
    }
}
