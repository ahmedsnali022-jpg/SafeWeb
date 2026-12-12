package com.safeweb.browser.policy

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * What the filter cost this page, counted rather than guessed.
 *
 * Every request the WebView hands us is counted, and the time spent inside the ad filter is
 * measured around the call. That answers the question "is the filter the lag or is it something
 * else" with a number from his own phone, on the page where he felt it, instead of an argument.
 *
 * Atomics, not locks: this runs on the interception thread for every subresource, and a
 * contended lock there would be the very problem it is meant to find.
 */
object EngineStats {

    private val requests = AtomicInteger(0)
    private val checks = AtomicInteger(0)
    private val totalNanos = AtomicLong(0)
    private val maxNanos = AtomicLong(0)

    /** A new page starts a new count. */
    fun reset() {
        requests.set(0)
        checks.set(0)
        totalNanos.set(0)
        maxNanos.set(0)
    }

    fun request() {
        requests.incrementAndGet()
    }

    fun check(nanos: Long) {
        checks.incrementAndGet()
        totalNanos.addAndGet(nanos)
        if (nanos > maxNanos.get()) maxNanos.set(nanos)
    }

    fun requestCount(): Int = requests.get()

    fun checkCount(): Int = checks.get()

    /** Three lines for the readout: how many requests, how much filter time, the worst single call. */
    fun summary(): String {
        val n = requests.get()
        val c = checks.get()
        val total = totalNanos.get()
        val worst = maxNanos.get()
        return buildString {
            append("Requests this page: ").append(n).append('\n')
            append("Ad filter checks: ").append(c)
            append(" (on ").append(c).append(" of ").append(n).append(" requests)\n")
            append("Ad filter time this page: ").append(ms(total))
            append(", largest single call: ").append(ms(worst))
        }
    }

    private fun ms(nanos: Long): String = String.format(java.util.Locale.US, "%.1f ms", nanos / 1_000_000.0)
}
