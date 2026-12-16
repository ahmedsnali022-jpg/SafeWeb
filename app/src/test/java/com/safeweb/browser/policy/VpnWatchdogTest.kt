package com.safeweb.browser.policy

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The native side starting and then stopping: what the heartbeat does with the answer, in
 * order. Alive keeps it; the first death restarts once; the second stops and says so.
 */
class VpnWatchdogTest {

    @Test
    fun aliveKeepsGoing() {
        assertEquals(VpnWatchdog.Action.CONTINUE, VpnWatchdog.next(true, 0))
        assertEquals(VpnWatchdog.Action.CONTINUE, VpnWatchdog.next(true, 1))
    }

    @Test
    fun theFirstDeathRestartsOnce() {
        assertEquals(VpnWatchdog.Action.RESTART, VpnWatchdog.next(false, 0))
    }

    @Test
    fun theSecondDeathGivesUp() {
        assertEquals(VpnWatchdog.Action.GIVE_UP, VpnWatchdog.next(false, 1))
        assertEquals(VpnWatchdog.Action.GIVE_UP, VpnWatchdog.next(false, 2))
    }
}
