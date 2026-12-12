package com.safeweb.browser.policy

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * The black-hole test: a connection to an address that never answers must fail inside the
 * bound, because a page that spins is the defect this build must not have.
 *
 * 192.0.2.1 is TEST-NET-1, reserved by RFC 5737 for exactly this: it is never routed.
 */
class LocalSocks5Test {

    private fun dialer(): LocalSocks5 = LocalSocks5(blocked = { false }, protect = { true })

    @Test
    fun aBlackHoleFailsInsideTheBound() {
        val started = System.currentTimeMillis()
        var failed = false
        try {
            val socket = Socket()
            dialer().connectBounded(socket, "192.0.2.1", 80, 600)
            socket.close()
        } catch (e: SocketTimeoutException) {
            failed = true
        } catch (e: Exception) {
            failed = true
        }
        val elapsed = System.currentTimeMillis() - started
        assertTrue("the dial must fail, not succeed", failed)
        assertTrue("it failed after ${elapsed}ms, which is past the bound", elapsed < 4_000)
    }

    @Test
    fun theBoundIsNotTheDefault() {
        // A bound of 200ms has to come back in well under a second, or the parameter is ignored.
        val started = System.currentTimeMillis()
        try {
            dialer().connectBounded(Socket(), "192.0.2.1", 80, 200)
            fail("this address must not connect")
        } catch (e: Exception) {
            // expected
        }
        val elapsed = System.currentTimeMillis() - started
        assertTrue("took ${elapsed}ms", elapsed < 2_000)
    }
}
