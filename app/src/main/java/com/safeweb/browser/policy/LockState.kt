package com.safeweb.browser.policy

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * The unlock state: per-host countdowns, per-host passes, and the unlock password.
 *
 * It is written to app-private storage AND mirrored outside it, because "Clear storage"
 * wipes app-private files and that would otherwise reset a running countdown. The
 * mirrors live in the app's media directories (Android/media/<pkg>), which survive a
 * data clear. On read every copy is merged with the most restrictive value winning, so
 * deleting one copy cannot shorten a wait.
 *
 * Each file is `<hmac-hex>\n<json>`. A file whose signature does not verify is ignored
 * and flagged, so editing the countdown by hand does not unlock anything.
 *
 * Residual holes, by design of Android, not of this class:
 *  - a file manager can delete the media-dir copies (Andoff should block file managers),
 *  - changing the system clock backwards is detected and compensated, but changing it
 *    forward past a deadline is not (Andoff should lock date/time).
 */
class LockState private constructor(private val context: Context) {

    data class Snapshot(
        /**
         * Long waits started by older builds, kept only so they still run out and open their
         * site. Nothing can start one any more: every page that offered it now has no way
         * past at all, so the setting that sized it was removed with it.
         */
        val countdowns: MutableMap<String, Long> = mutableMapOf(),
        /** Hosts the user blocked for good from the block page. Final: nothing removes them. */
        val blocked: MutableSet<String> = mutableSetOf(),
        /** Hosts the user allowed for good from the decision list. A permanent block wins. */
        val allowed: MutableSet<String> = mutableSetOf(),
        /**
         * The subset of allowed that the address check opened rather than him, so Protection
         * can say which is which and he can take one back the same way.
         */
        val reviewOpened: MutableSet<String> = mutableSetOf(),
        /** Hosts whose wait the review button already shortened once. One per host, for good. */
        val shortenedWaits: MutableSet<String> = mutableSetOf(),
        val passes: MutableMap<String, Long> = mutableMapOf(),
        var salt: String = "",
        var hash: String = "",
        var passMinutes: Int = DEFAULT_PASS_MINUTES,
        var lastSeen: Long = 0L,
        /** Wrong passwords since the last good one. Five of them cost a wait. */
        var failures: Int = 0,
        /** While this is in the future, the password is not even checked. */
        var lockedUntil: Long = 0L,
        /** How long a site on no list waits before it opens. Ten minutes by default. */
        var unlistedWaitMinutes: Int = DEFAULT_UNLISTED_WAIT_MINUTES,
        /**
         * Unlisted sites waiting to open: the host he asked for, to the moment it opens.
         * One entry per site and not per suffix, because this is also the list the Waiting
         * screen draws, and a site must be one row there.
         */
        val waits: MutableMap<String, Long> = mutableMapOf(),
        /** When each of those waits started, so the bar can show elapsed over the window. */
        val waitStarts: MutableMap<String, Long> = mutableMapOf(),
        /**
         * The salt the device label is hashed with. It lives here, inside the signed file, so
         * it survives a data clear with everything else.
         */
        var deviceSalt: String = "",
        /** The hashed device label of the phone this state was last written on. */
        var device: String = "",
        /**
         * What changed, newest last: time, a short device label and what happened. Bounded, so
         * it can tell him what happened while a copy was out of reach without growing forever.
         */
        val log: MutableList<String> = mutableListOf(),
    )

    private val lock = Any()
    private var snapshot: Snapshot = Snapshot()
    private var loaded = false
    private var sawBadSignature = false

    /**
     * Passes from the one-list page, in memory only. They are deliberately not part of the
     * snapshot and never written anywhere, so closing SafeWeb ends them whatever time was
     * left, and a data clear, a mirror copy or a restart cannot bring one back.
     */
    private val sessionPasses = mutableMapOf<String, Long>()

    fun tampered(): Boolean = synchronized(lock) { ensureLoaded(); sawBadSignature }

    // ---- countdown / pass ------------------------------------------------------------

    /** Milliseconds left on a running countdown for this host, 0 when none is running. */
    fun countdownRemaining(host: String): Long = synchronized(lock) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        var best = 0L
        for (suffix in suffixes(host)) {
            val deadline = snapshot.countdowns[suffix] ?: continue
            if (deadline > now) best = maxOf(best, deadline - now)
        }
        best
    }

    /** Milliseconds left on an active pass for this host, 0 when there is none. */
    fun passRemaining(host: String): Long = synchronized(lock) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        var best = 0L
        for (suffix in suffixes(host)) {
            val expiry = snapshot.passes[suffix] ?: continue
            if (expiry > now) best = maxOf(best, expiry - now)
        }
        for (suffix in suffixes(host)) {
            val expiry = sessionPasses[suffix] ?: continue
            if (expiry > now) best = maxOf(best, expiry - now)
        }
        best
    }

    fun hasPass(host: String): Boolean = passRemaining(host) > 0

    fun grantPass(host: String, proof: PasswordProof, minutes: Int = -1) = synchronized(lock) {
        require(proof.action == GateRule.Action.OPEN_WITH_PASSWORD || proof.action == GateRule.Action.REMOVE_OWN_BLOCK)
        ensureLoaded()
        proofHolds(proof)
        ensureLoaded()
        val now = System.currentTimeMillis()
        val length = if (minutes > 0) minutes else snapshot.passMinutes
        val expiry = now + length * 60_000L
        for (suffix in suffixes(host)) {
            snapshot.countdowns.remove(suffix)
            snapshot.passes[suffix] = expiry
        }
        snapshot.lastSeen = now
        persist()
    }

    /**
     * The pass the one-list page gives. A single adult-list flag can be wrong, so the
     * password opens the site, but only for a fixed short window and with nothing
     * remembered: this pass is held in memory, it is not an allow, and it is gone when the
     * window ends or SafeWeb is closed.
     */
    fun grantSessionPass(host: String, proof: PasswordProof) = synchronized(lock) {
        require(proof.action == GateRule.Action.OPEN_WITH_PASSWORD || proof.action == GateRule.Action.REMOVE_OWN_BLOCK)
        ensureLoaded()
        proofHolds(proof)
        val expiry = System.currentTimeMillis() + SUSPECT_PASS_MINUTES * 60_000L
        for (suffix in suffixes(host)) sessionPasses[suffix] = expiry
    }

    // ---- settings --------------------------------------------------------------------

    /**
     * A site on no list does not open on the first ask. It enters a short wait first, so
     * that a link somebody sent cannot open a page he never chose to open.
     */
    fun startUnlistedWait(host: String): Long = synchronized(lock) {
        ensureLoaded()
        val key = host.lowercase().trimEnd('.')
        val now = System.currentTimeMillis()
        val running = snapshot.waits[key] ?: 0L
        if (running > now) return@synchronized running - now
        val deadline = now + snapshot.unlistedWaitMinutes * 60_000L
        snapshot.waits[key] = deadline
        snapshot.waitStarts[key] = now
        snapshot.lastSeen = now
        note("wait started $key")
        persist()
        deadline - now
    }

    /**
     * Whether the review button can still shorten this site's wait. It cannot when the wait is
     * already an hour or less, and it cannot twice: the record of a shortening is permanent, so
     * the button cannot be pressed over and over to walk the wait down to nothing.
     */
    fun waitCanBeShortened(host: String): Boolean = synchronized(lock) {
        ensureLoaded()
        val key = host.lowercase().trimEnd('.')
        if (key in snapshot.shortenedWaits) return@synchronized false
        unlistedWaitRemaining(host) > SHORT_WAIT_MINUTES * 60_000L
    }

    /**
     * The one shortening the review button offers: a wait longer than an hour becomes an hour,
     * once per host. It never removes the wait and it cannot be repeated.
     */
    fun shortenWait(host: String) = synchronized(lock) {
        ensureLoaded()
        val key = host.lowercase().trimEnd('.')
        if (key in snapshot.shortenedWaits) return@synchronized
        val now = System.currentTimeMillis()
        val deadline = snapshot.waits[key] ?: return@synchronized
        if (deadline <= now) return@synchronized
        val target = now + SHORT_WAIT_MINUTES * 60_000L
        if (deadline > target) {
            snapshot.waits[key] = target
            snapshot.waitStarts[key] = now
        }
        snapshot.shortenedWaits.add(key)
        snapshot.lastSeen = now
        note("wait shortened $key")
        persist()
    }

    /** Milliseconds left on this site's wait, 0 when it is not waiting. */
    fun unlistedWaitRemaining(host: String): Long = synchronized(lock) {
        ensureLoaded()
        val deadline = snapshot.waits[host.lowercase().trimEnd('.')] ?: 0L
        val now = System.currentTimeMillis()
        if (deadline > now) deadline - now else 0L
    }

    /**
     * Drop a long wait that an older build started. It exists so the cancel row on the block
     * page works on one of those too, rather than sitting there doing nothing.
     */
    fun clearCountdown(host: String) = synchronized(lock) {
        ensureLoaded()
        var changed = false
        for (suffix in suffixes(host)) {
            if (snapshot.countdowns.remove(suffix) != null) changed = true
        }
        if (changed) persist()
    }

    /** The sites waiting to open, nearest first, as host, start and deadline. */
    fun unlistedWaits(): List<Triple<String, Long, Long>> = synchronized(lock) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        snapshot.waits.entries
            .filter { it.value > now }
            .sortedBy { it.value }
            .map { Triple(it.key, snapshot.waitStarts[it.key] ?: (it.value - snapshot.unlistedWaitMinutes * 60_000L), it.value) }
    }

    /**
     * Cancel an entry from the waiting list. It does not open the site: the site stays
     * blocked, exactly as it was before anybody asked for it.
     */
    fun cancelEntry(host: String) = synchronized(lock) {
        ensureLoaded()
        val key = host.lowercase().trimEnd('.')
        snapshot.waits.remove(key)
        snapshot.waitStarts.remove(key)
        snapshot.lastSeen = System.currentTimeMillis()
        note("wait cancelled $key")
        persist()
    }

    fun unlistedWaitMinutes(): Int = synchronized(lock) { ensureLoaded(); snapshot.unlistedWaitMinutes }

    /** The period in days, which is the unit he sets: one week to one month. */
    fun countdownDays(): Int = (unlistedWaitMinutes() / (24 * 60)).coerceIn(7, 30)

    fun setCountdownDays(days: Int) {
        setUnlistedWaitMinutes(days.coerceIn(7, 30) * 24 * 60)
    }

    /** True when this host is waiting to open by itself. */
    fun isWaiting(host: String): Boolean = synchronized(lock) {
        ensureLoaded()
        snapshot.waitStarts.containsKey(host.lowercase().trimEnd('.'))
    }
    fun setUnlistedWaitMinutes(minutes: Int) = synchronized(lock) {
        ensureLoaded()
        snapshot.unlistedWaitMinutes = minutes.coerceIn(MIN_UNLISTED_WAIT_MINUTES, MAX_UNLISTED_WAIT_MINUTES)
        persist()
    }

    fun passMinutes(): Int = synchronized(lock) { ensureLoaded(); snapshot.passMinutes }

    fun setPassMinutes(minutes: Int) = synchronized(lock) {
        ensureLoaded()
        snapshot.passMinutes = minutes.coerceIn(1, MAX_PASS_MINUTES)
        persist()
    }

    // ---- password --------------------------------------------------------------------

    // ---- permanent block -------------------------------------------------------------

    /** True when the user blocked this host for good. It never expires and nothing clears it. */
    fun isPermanentlyBlocked(host: String): Boolean = synchronized(lock) {
        ensureLoaded()
        suffixes(host).any { snapshot.blocked.contains(it) }
    }

    /** Block a host for good, and drop any wait or pass it had. There is no way back. */
    fun blockPermanently(host: String) = synchronized(lock) {
        ensureLoaded()
        val key = host.lowercase().trimEnd('.')
        if (key.isEmpty()) return@synchronized
        snapshot.blocked.add(key)
        snapshot.countdowns.remove(key)
        snapshot.passes.remove(key)
        snapshot.waits.remove(key)
        snapshot.waitStarts.remove(key)
        note("blocked for good $key")
        persist()
    }

    /** Countdowns still running, longest first is not needed: soonest first. */
    fun pendingCountdowns(): List<Pair<String, Long>> = synchronized(lock) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        snapshot.countdowns.entries
            .filter { it.value > now }
            .map { it.key to (it.value - now) }
            .sortedBy { it.second }
    }

    fun hasPassword(): Boolean = synchronized(lock) { ensureLoaded(); snapshot.hash.isNotEmpty() }

    /**
     * Sets a password. When one already exists the old one has to be given, so a phone
     * left open on the settings screen cannot be handed to somebody else with a new
     * password on it.
     */
    fun changePassword(oldPassword: String, newPassword: String): Boolean = synchronized(lock) {
        ensureLoaded()
        if (snapshot.hash.isNotEmpty() && !matches(oldPassword)) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        snapshot.salt = Base64.encodeToString(salt, Base64.NO_WRAP)
        snapshot.hash = Base64.encodeToString(pbkdf2(newPassword, salt), Base64.NO_WRAP)
        snapshot.failures = 0
        snapshot.lockedUntil = 0L
        persist()
        true
    }

    /** What a password attempt did. */
    /**
     * Proof that the password was entered correctly for an action that opens something.
     *
     * The constructor is internal and the only producer is [attemptPassword], so the calls that
     * open a site cannot be made without a correct password: a screen that wants to open one has
     * to come through here, and a screen that merely closes something never has to. A proof for
     * a free action cannot be built at all, because the check below refuses it, which is what
     * stops a later row from putting the password back on blocking.
     */
    class PasswordProof internal constructor(
        val action: GateRule.Action,
        internal val digest: ByteArray,
    ) {
        init {
            require(GateRule.requiresPassword(action)) {
                "a free action opens nothing and needs no proof: $action"
            }
        }
    }

    /**
     * The proof has to match the password stored right now.
     *
     * The constructor is internal, so a file in this module can name the type; what it cannot do
     * is fill it. The only value that satisfies this check is the stored PBKDF2 hash, which
     * [attemptPassword] reads after a correct password and nothing else hands out. A screen that
     * wants to open a site without a password therefore has to read the app's private state file
     * itself, which is a different act from forgetting to ask, and it is the limit of what one
     * process can enforce. Called with the lock held.
     */
    private fun proofHolds(proof: PasswordProof) {
        val stored = Base64.decode(snapshot.hash, Base64.NO_WRAP)
        require(stored.isNotEmpty() && MessageDigest.isEqual(stored, proof.digest)) {
            "opening a site needs a proof from a correct password"
        }
    }

    sealed class Attempt {
        class Ok(val proof: PasswordProof) : Attempt()
        /** Wrong, with how many tries are left before the wait. */
        class Wrong(val triesLeft: Int) : Attempt()
        /** Refused without checking, because the last five wrong tries are still counting down. */
        class Locked(val remainingMs: Long) : Attempt()
    }

    fun passwordLockRemaining(): Long = synchronized(lock) {
        ensureLoaded()
        maxOf(0L, snapshot.lockedUntil - System.currentTimeMillis())
    }

    fun triesLeft(): Int = synchronized(lock) {
        ensureLoaded()
        (TRIES_PER_LOCK - snapshot.failures % TRIES_PER_LOCK).coerceIn(1, TRIES_PER_LOCK)
    }

    /**
     * Checks a password and counts the failure. Five wrong tries cost five minutes, and
     * every five after that doubles it, up to a day. A good password clears the count.
     */
    fun attemptPassword(
        password: String,
        action: GateRule.Action = GateRule.Action.OPEN_WITH_PASSWORD,
    ): Attempt = synchronized(lock) {
        ensureLoaded()
        if (snapshot.hash.isEmpty()) return@synchronized Attempt.Wrong(TRIES_PER_LOCK)
        val remaining = snapshot.lockedUntil - System.currentTimeMillis()
        if (remaining > 0) return@synchronized Attempt.Locked(remaining)
        if (matches(password)) {
            snapshot.failures = 0
            snapshot.lockedUntil = 0L
            persist()
            return@synchronized Attempt.Ok(
                PasswordProof(action, Base64.decode(snapshot.hash, Base64.NO_WRAP))
            )
        }
        snapshot.failures += 1
        if (snapshot.failures % TRIES_PER_LOCK == 0) {
            val step = snapshot.failures / TRIES_PER_LOCK
            val minutes = lockMinutesFor(step)
            snapshot.lockedUntil = System.currentTimeMillis() + minutes * 60_000L
            persist()
            return@synchronized Attempt.Locked(minutes * 60_000L)
        }
        persist()
        Attempt.Wrong(TRIES_PER_LOCK - snapshot.failures % TRIES_PER_LOCK)
    }

    private fun matches(password: String): Boolean {
        if (snapshot.hash.isEmpty()) return false
        val salt = Base64.decode(snapshot.salt, Base64.NO_WRAP)
        val expected = Base64.decode(snapshot.hash, Base64.NO_WRAP)
        return MessageDigest.isEqual(expected, pbkdf2(password, salt))
    }

    /** 5 minutes, then 10, 20, 40 ... capped at a day. */
    private fun lockMinutesFor(step: Int): Long {
        var minutes = BASE_LOCK_MINUTES
        var i = 1
        while (i < step && minutes < MAX_LOCK_MINUTES) {
            minutes *= 2
            i++
        }
        return minutes.coerceAtMost(MAX_LOCK_MINUTES)
    }

    fun setPassword(password: String) = synchronized(lock) {
        ensureLoaded()
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        snapshot.salt = Base64.encodeToString(salt, Base64.NO_WRAP)
        snapshot.hash = Base64.encodeToString(pbkdf2(password, salt), Base64.NO_WRAP)
        note("password set")
        persist()
    }

    /** A host he allowed from the decision list, or a parent of it. A permanent block wins. */
    fun isAllowed(host: String): Boolean = synchronized(lock) {
        ensureLoaded()
        val chain = suffixes(host)
        if (chain.any { it in snapshot.blocked }) return false
        chain.any { it in snapshot.allowed || it in revealed }
    }

    /** Remember "open this site" from the decision list, for good. */
    fun allowHost(host: String, proof: PasswordProof) {
        require(proof.action == GateRule.Action.OPEN_WITH_PASSWORD || proof.action == GateRule.Action.REMOVE_OWN_BLOCK)
        synchronized(lock) {
            ensureLoaded()
            proofHolds(proof)
            allowHostInside(host)
        }
    }

    /**
     * The one opening with no password behind it: a countdown he set has run out. It is
     * internal so no screen is offered it, and it is named for its only caller. This is the
     * seam a future row could abuse, and it is written here rather than hidden.
     */
    internal fun allowHostOnWaitExpiry(host: String) = allowHostNow(host)

    /**
     * The other opening with no password behind it: the kind rule judged the page a hospital, a
     * school, a government body or a bank and let it through. That is the app's own decision, not
     * his, and the verdict is written down in Protection where he can take it back.
     */
    internal fun revealForThisSession(host: String) {
        val key = host.lowercase().trimEnd('.')
        if (key.isEmpty()) return
        synchronized(lock) { revealed.add(key) }
    }

    /**
     * Opens this host for the rest of the process only. Never written to disk: nothing but him
     * with a password may add to the allow list, and a page that names itself well enough used to
     * do exactly that.
     */
    private val revealed = HashSet<String>()

    private fun allowHostNow(host: String) {
        synchronized(lock) {
            ensureLoaded()
            allowHostInside(host)
        }
    }

    private fun allowHostInside(host: String) {
        val key = host.lowercase().trimEnd('.')
        if (key.isEmpty() || key in snapshot.blocked) return
        snapshot.allowed.add(key)
        note("allow $key")
        persist()
    }

    /** The hosts the address check opened, for the line under them in Protection. */
    fun reviewOpenedHosts(): Set<String> = synchronized(lock) {
        ensureLoaded()
        snapshot.reviewOpened.toSet()
    }

    /** The sites he allowed himself, for the Protection screen. */
    fun allowedHosts(): List<String> = synchronized(lock) {
        ensureLoaded()
        snapshot.allowed.sorted()
    }

    /** Take back one of his own allows. The site goes back to the ordinary rules. */
    /**
     * Open a site because the address check passed: an allow like any other, with a note of
     * how it was decided. The hard block, the adult lists and the name rule still win.
     */
    fun openByReview(host: String) {
        synchronized(lock) {
            ensureLoaded()
            val key = host.lowercase().trimEnd('.')
            if (key.isEmpty() || key in snapshot.blocked) return
            snapshot.allowed.add(key)
            snapshot.reviewOpened.add(key)
            note("review opened $key")
            persist()
        }
    }

    fun removeAllowed(host: String) {
        synchronized(lock) {
            ensureLoaded()
            val key = host.lowercase().trimEnd('.')
            val gone = snapshot.allowed.remove(key)
            snapshot.reviewOpened.remove(key)
            if (gone) {
                note("allow removed $key")
                persist()
            }
        }
    }

    fun checkPassword(password: String): Boolean = synchronized(lock) {
        ensureLoaded()
        if (snapshot.hash.isEmpty()) return false
        val salt = Base64.decode(snapshot.salt, Base64.NO_WRAP)
        val expected = Base64.decode(snapshot.hash, Base64.NO_WRAP)
        MessageDigest.isEqual(expected, pbkdf2(password, salt))
    }

    // ---- storage ---------------------------------------------------------------------

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        // The vault is the copy that outlives a data clear. When the private file is gone, which
        // is exactly what Clear storage does, the vault is read first and written back where the
        // rest of this method expects it. A vault that will not open leaves the app with nothing,
        // which the caller treats as a locked start.
        val primary = stateFiles().first()
        if (!primary.isFile) {
            RestoreVault.load(context)?.let { bytes ->
                try {
                    primary.parentFile?.mkdirs()
                    primary.writeBytes(bytes)
                } catch (e: Exception) {
                    Log.w(TAG, "cannot restore from the vault: ${e.javaClass.simpleName}")
                }
            }
        }
        val merged = Snapshot()
        // The two wait lengths are read from the files, not from the defaults: a default that
        // starts at the longest value would silently undo every shorter choice he makes.
        merged.unlistedWaitMinutes = 0
        merged.passMinutes = 0
        var any = false
        for (file in stateFiles() + legacyFiles()) {
            val parsed = readFile(file) ?: continue
            any = true
            for ((k, v) in parsed.waits) {
                merged.waits[k] = maxOf(merged.waits[k] ?: 0L, v)
            }
            for ((k, v) in parsed.waitStarts) {
                merged.waitStarts[k] = minOf(merged.waitStarts[k] ?: v, v)
            }
            for ((k, v) in parsed.countdowns) {
                merged.countdowns[k] = maxOf(merged.countdowns[k] ?: 0L, v)
            }
            for (k in parsed.blocked) {
                merged.blocked.add(k)
            }
            for (k in parsed.allowed) {
                merged.allowed.add(k)
            }
            for ((k, v) in parsed.passes) {
                val existing = merged.passes[k]
                merged.passes[k] = if (existing == null) v else minOf(existing, v)
            }
            if (merged.hash.isEmpty() && parsed.hash.isNotEmpty()) {
                merged.salt = parsed.salt
                merged.hash = parsed.hash
            }
            // A shorter pass is the stricter value, but an unset one is not a value: 0 means
            // nothing has been read yet, so the first file decides rather than the default.
            merged.passMinutes = if (merged.passMinutes <= 0) parsed.passMinutes
            else minOf(merged.passMinutes, parsed.passMinutes)
            merged.failures = maxOf(merged.failures, parsed.failures)
            merged.lockedUntil = maxOf(merged.lockedUntil, parsed.lockedUntil)
            // A longer wait is the stricter value, so the merge keeps it.
            merged.unlistedWaitMinutes = maxOf(merged.unlistedWaitMinutes, parsed.unlistedWaitMinutes)
            merged.lastSeen = maxOf(merged.lastSeen, parsed.lastSeen)
            merged.reviewOpened.addAll(parsed.reviewOpened)
            merged.shortenedWaits.addAll(parsed.shortenedWaits)
        }
        merged.allowed.removeAll(merged.blocked)
        merged.reviewOpened.retainAll(merged.allowed)
        // Ten minutes was the old default and is no longer one of the choices: anything shorter
        // than the shortest choice is raised to the default when the state loads.
        merged.unlistedWaitMinutes = if (merged.unlistedWaitMinutes < MIN_UNLISTED_WAIT_MINUTES)
            DEFAULT_UNLISTED_WAIT_MINUTES
        else merged.unlistedWaitMinutes.coerceAtMost(MAX_UNLISTED_WAIT_MINUTES)
        // The pass a finished wait or the Waiting screen's password route grants.
        merged.passMinutes = if (merged.passMinutes <= 0) DEFAULT_PASS_MINUTES
        else merged.passMinutes.coerceIn(1, MAX_PASS_MINUTES)
        snapshot = merged
        if (!any) return
        // A clock set backwards must not shorten a wait: shift every deadline forward.
        val now = System.currentTimeMillis()
        if (snapshot.lastSeen > now + 60_000L) {
            val skew = snapshot.lastSeen - now
            for (k in snapshot.waits.keys.toList()) {
                snapshot.waits[k] = snapshot.waits[k]!! + skew
            }
            for (k in snapshot.countdowns.keys.toList()) {
                snapshot.countdowns[k] = snapshot.countdowns[k]!! + skew
            }
            for (k in snapshot.passes.keys.toList()) {
                snapshot.passes[k] = snapshot.passes[k]!! + skew
            }
        }
        sweepExpired(now)
        sweepExpiredWaits(now)
    }

    /**
     * A wait that has run out opens the site and leaves the list. Kept separate from the long
     * countdown so the Waiting screen can never show one as if it were the other.
     */
    private fun sweepExpiredWaits(now: Long) {
        val expired = snapshot.waits.filterValues { it <= now }
        if (expired.isEmpty()) return
        for (host in expired.keys) {
            snapshot.waits.remove(host)
            snapshot.waitStarts.remove(host)
            snapshot.allowed.add(host)
        }
        persist()
    }

    /** Countdowns that have run out turn into one pass, once. */
    private fun sweepExpired(now: Long) {
        val expired = snapshot.countdowns.filterValues { it <= now }
        if (expired.isEmpty()) return
        for ((host, deadline) in expired) {
            snapshot.countdowns.remove(host)
            // SafeWeb: when the wait ends the site opens for good, not for a timed window.
            snapshot.allowed.add(host)
        }
        persist()
    }

    private fun persist() {
        sweepExpired(System.currentTimeMillis())
        val payload = JSONObject().apply {
            put("v", 1)
            put("countdowns", jsonOf(snapshot.countdowns))
            put("waits", jsonOf(snapshot.waits))
            put("waitStarts", jsonOf(snapshot.waitStarts))
            put("passes", jsonOf(snapshot.passes))
            put("blocked", org.json.JSONArray(snapshot.blocked.toList()))
            put("allowed", org.json.JSONArray(snapshot.allowed.toList()))
            put("reviewOpened", org.json.JSONArray(snapshot.reviewOpened.toList()))
            put("shortenedWaits", org.json.JSONArray(snapshot.shortenedWaits.toList()))
            put("deviceSalt", snapshot.deviceSalt)
            put("device", snapshot.device)
            put("log", org.json.JSONArray(snapshot.log.toList()))
            put("salt", snapshot.salt)
            put("hash", snapshot.hash)
            put("passMinutes", snapshot.passMinutes)
            put("failures", snapshot.failures)
            put("lockedUntil", snapshot.lockedUntil)
            put("unlistedWaitMinutes", snapshot.unlistedWaitMinutes)
            put("lastSeen", snapshot.lastSeen)
        }.toString()
        val signed = sign(payload) + "\n" + payload
        // The copy that survives Clear storage. Its failure is not fatal: the app still has the
        // files, it just has no copy for after a clear, and the state load knows that.
        RestoreVault.save(context, signed.toByteArray(Charsets.UTF_8))
        for (file in stateFiles()) {
            try {
                file.parentFile?.mkdirs()
                val temp = File(file.parentFile, file.name + ".tmp")
                temp.writeText(signed)
                if (file.exists()) file.delete()
                if (!temp.renameTo(file)) throw java.io.IOException("rename failed")
            } catch (e: Exception) {
                Log.w(TAG, "cannot write lock state to ${file.absolutePath}: ${e.message}")
            }
        }
        // The password, the counters and the lists also go into the copies that survive a data
        // clear and a reinstall, alongside the preferences and his block list.
        StateVault.requestSave(context)
    }

    private fun readFile(file: File): Snapshot? {
        if (!file.isFile) return null
        return try {
            val text = file.readText()
            val split = text.indexOf('\n')
            if (split <= 0) return null
            val sig = text.substring(0, split)
            val payload = text.substring(split + 1)
            if (sig != sign(payload)) {
                Log.w(TAG, "lock state at ${file.absolutePath} failed its signature check")
                sawBadSignature = true
                return null
            }
            val json = JSONObject(payload)
            val snap = Snapshot()
            json.optJSONObject("waits")?.let { obj ->
                for (key in obj.keys()) snap.waits[key.lowercase()] = obj.optLong(key)
            }
            json.optJSONObject("waitStarts")?.let { obj ->
                for (key in obj.keys()) snap.waitStarts[key.lowercase()] = obj.optLong(key)
            }
            json.optJSONObject("countdowns")?.let { obj ->
                for (key in obj.keys()) snap.countdowns[key.lowercase()] = obj.optLong(key)
            }
            json.optJSONObject("passes")?.let { obj ->
                for (key in obj.keys()) snap.passes[key.lowercase()] = obj.optLong(key)
            }
            json.optJSONArray("log")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "")
                    if (value.isNotEmpty()) snap.log.add(value)
                }
                while (snap.log.size > MAX_LOG_ENTRIES) snap.log.removeAt(0)
            }
            json.optJSONArray("shortenedWaits")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "").lowercase().trimEnd('.')
                    if (value.isNotEmpty()) snap.shortenedWaits.add(value)
                }
            }
            json.optJSONArray("reviewOpened")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "").lowercase().trimEnd('.')
                    if (value.isNotEmpty()) snap.reviewOpened.add(value)
                }
            }
            json.optJSONArray("allowed")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "").lowercase().trimEnd('.')
                    if (value.isNotEmpty()) snap.allowed.add(value)
                }
            }
            json.optJSONArray("blocked")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val value = arr.optString(i, "")
                    if (value.isNotEmpty()) snap.blocked.add(value.lowercase())
                }
            }
            snap.salt = json.optString("salt", "")
            snap.deviceSalt = json.optString("deviceSalt", "")
            snap.device = json.optString("device", "")
            snap.hash = json.optString("hash", "")
            snap.passMinutes = json.optInt("passMinutes", DEFAULT_PASS_MINUTES)
            snap.failures = json.optInt("failures", 0)
            snap.lockedUntil = json.optLong("lockedUntil", 0L)
            snap.unlistedWaitMinutes = json.optInt("unlistedWaitMinutes", DEFAULT_UNLISTED_WAIT_MINUTES)
            snap.lastSeen = json.optLong("lastSeen", 0L)
            snap
        } catch (e: Exception) {
            Log.w(TAG, "cannot read lock state at ${file.absolutePath}: ${e.message}")
            null
        }
    }

    private fun stateFiles(): List<File> {
        val files = mutableListOf(File(context.filesDir, FILE_NAME))
        context.getExternalMediaDirs()?.forEach { dir ->
            if (dir != null) files.add(File(dir, FILE_NAME))
        }
        return files
    }

    /** The files earlier builds wrote, read so an update keeps what is already there. */
    private fun legacyFiles(): List<File> {
        val files = mutableListOf(File(context.filesDir, LEGACY_FILE_NAME))
        context.getExternalMediaDirs()?.forEach { dir ->
            if (dir != null) files.add(File(dir, LEGACY_FILE_NAME))
        }
        return files
    }

    /**
     * The label for this phone, hashed with the salt in the state. Recorded, never trusted:
     * the signature on the file is what makes a restore real.
     */
    private fun deviceLabel(): String? {
        val salt = try {
            Base64.decode(snapshot.deviceSalt, Base64.NO_WRAP)
        } catch (e: Exception) {
            ByteArray(0)
        }
        if (salt.isEmpty()) return null
        return DeviceIdentity.fingerprint(context, salt)?.take(16)
    }

    /** Append to the change log without writing, for the mutations that write anyway. */
    private fun note(event: String) {
        if (snapshot.deviceSalt.isEmpty()) {
            val bytes = ByteArray(16)
            SecureRandom().nextBytes(bytes)
            snapshot.deviceSalt = Base64.encodeToString(bytes, Base64.NO_WRAP)
        }
        val label = deviceLabel() ?: "unknown"
        snapshot.device = label
        snapshot.log.add(System.currentTimeMillis().toString() + "|" + label + "|" + event)
        while (snapshot.log.size > MAX_LOG_ENTRIES) snapshot.log.removeAt(0)
    }

    /** Record something that happened, on its own. */
    fun log(event: String) = synchronized(lock) {
        ensureLoaded()
        note(event)
        persist()
    }

    /** The change log, newest last, for a screen that wants to show it. */
    fun changeLog(): List<String> = synchronized(lock) { ensureLoaded(); snapshot.log.toList() }

    companion object {
        private const val TAG = "LockState"
        private const val FILE_NAME = "sw-c8a41e.dat"
        /** The name earlier builds wrote. Read once, then replaced by the current one. */
        private const val LEGACY_FILE_NAME = "safeweb-lock.json"
        private const val HMAC_KEY = "safeweb-lock-state-v1-9f2c6a1d4b7e"
        private const val ITERATIONS = 60_000
        const val TRIES_PER_LOCK = 5
        const val BASE_LOCK_MINUTES = 5L
        const val MAX_LOCK_MINUTES = 24L * 60L
        /** The wait on a site on no list: an hour at the shortest, a week at the longest. */
        /** One week. Below this the countdown is a door that opens itself too easily. */
        const val MIN_UNLISTED_WAIT_MINUTES = 7 * 24 * 60
        const val DEFAULT_UNLISTED_WAIT_MINUTES = 30 * 24 * 60
        /** One month. Above this he is not choosing a wait, he is forgetting the site. */
        const val MAX_UNLISTED_WAIT_MINUTES = 30 * 24 * 60
        /** The pass a wait grants when the password is used from the Waiting screen. */
        const val DEFAULT_PASS_MINUTES = 10
        const val MAX_PASS_MINUTES = 120
        /** What the review button can shorten a wait to, once. */
        const val SHORT_WAIT_MINUTES = 60
        /** How much of the change log is kept. */
        const val MAX_LOG_ENTRIES = 200
        /** The one-list pass: one visit's worth, fixed, and it dies with the process. */
        const val SUSPECT_PASS_MINUTES = 15

        @Volatile
        private var instance: LockState? = null

        fun get(context: Context): LockState =
            instance ?: synchronized(this) {
                instance ?: LockState(context.applicationContext).also { instance = it }
            }

        private fun suffixes(host: String): List<String> {
            val out = ArrayList<String>(4)
            var h = host.lowercase().trimEnd('.')
            while (h.isNotEmpty()) {
                out.add(h)
                val dot = h.indexOf('.')
                if (dot < 0) break
                h = h.substring(dot + 1)
            }
            return out
        }

        private fun sign(payload: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(HMAC_KEY.toByteArray(), "HmacSHA256"))
            return mac.doFinal(payload.toByteArray()).joinToString("") { "%02x".format(it) }
        }

        private fun jsonOf(map: Map<String, Long>): JSONObject {
            val obj = JSONObject()
            for ((k, v) in map) obj.put(k, v)
            return obj
        }

        private fun pbkdf2(password: String, salt: ByteArray): ByteArray {
            val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)
            // PBKDF2WithHmacSHA256 only exists from API 26; older devices get SHA1, which
            // is still a slow salted KDF and is only guarding a local unlock screen.
            val algorithm = try {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            } catch (e: java.security.NoSuchAlgorithmException) {
                SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            }
            return algorithm.generateSecret(spec).encoded
        }
    }
}
