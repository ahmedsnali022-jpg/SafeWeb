package com.safeweb.browser.policy

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.safeweb.browser.filter.AdBlock
import androidx.appcompat.app.AppCompatActivity
import com.cookiegames.smartcookie.BuildConfig
import com.cookiegames.smartcookie.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Protection: the parental controls screen.
 *
 * Every number on it is read from the loaded tables at runtime, and the version string comes
 * from the one BuildConfig field, so this screen and the settings list cannot disagree.
 */
class ProtectionActivity : AppCompatActivity() {

    private lateinit var lock: LockState
    private lateinit var root: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        // The window theme, decided the same way the browser decides its own.
        setTheme(ThemeChoice.style(this))
        super.onCreate(savedInstanceState)
        lock = LockState.get(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        setContentView(ScrollView(this).apply { addView(root) })
        safeBuild()
    }

    override fun onResume() {
        super.onResume()
        safeBuild()
    }

    /**
     * This screen has closed the app twice tonight with nothing to read. Whatever goes wrong
     * inside it is now drawn on the screen instead, so the reason is visible without a log.
     */
    private fun safeBuild() {
        try {
            lock = LockState.get(this)
            build()
        } catch (t: Throwable) {
            showFailure(t)
        }
    }

    private fun showFailure(t: Throwable) {
        try {
            root.removeAllViews()
            root.addView(label(getString(R.string.prot_title), 22, true, Gravity.END))
            root.addView(label(getString(R.string.prot_failed_detail), 13, false, Gravity.START))
            root.addView(label("${t.javaClass.name}: ${t.message}", 13, false, Gravity.START))
            val trace = t.stackTrace.take(8)
                    .joinToString("\n") { "${it.fileName}:${it.lineNumber} ${it.methodName}" }
            root.addView(label(trace, 11, false, Gravity.START))
        } catch (ignored: Throwable) {
            // nothing left to do: the screen is already failing
        }
    }

    private fun build() {
        root.removeAllViews()
        title()
        tableCard()
        downloadsCard()
        passwordSection()
        vpnSection()
        waitingRow()
        blockedSection()
        allowedSection()
        wordsSection()
    }

    private fun title() {
        root.addView(label(getString(R.string.prot_title), 22, true, Gravity.END))
    }

    /** The five counts, from the loaded binaries rather than from a constant. */
    private fun tableCard() {
        val state = DomainPolicy.state(this)
        val policy = (state as? DomainPolicy.PolicyState.Ready)?.policy
        val card = card()
        if (policy == null) {
            card.addView(label(getString(R.string.prot_tables_failed), 14, false, Gravity.END))
        } else {
            card.addView(label(getString(R.string.prot_tables_on), 15, true, Gravity.END))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            row.addView(number(policy.allowCount, getString(R.string.prot_allow)))
            row.addView(number(policy.hardBlockCount, getString(R.string.prot_hard)))
            row.addView(number(policy.essentialsCount, getString(R.string.prot_essentials)))
            row.addView(number(policy.sharedHostingCount, getString(R.string.prot_shared)))
            card.addView(row)
            // The ad list is the fifth table and the one that does the quiet work: it only
            // ever touches subresources, so its count sits on its own line.
            val adsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, 0)
            }
            adsRow.addView(number(policy.adsCount, getString(R.string.prot_ads)))
            card.addView(adsRow)
            val footer = label(
                getString(R.string.prot_footer, BuildConfig.BUILD_LABEL, now()),
                12, false, Gravity.END
            )
            // Hidden readout: a long press on the version line shows the last page's own
            // timings and whether the ad filter was on for that load.
            footer.setOnLongClickListener {
                val reading = PageTiming.last(this)
                val crash = CrashLog.read(this)
                val message = buildString {
                    append(reading ?: getString(R.string.prot_timing_empty))
                    append("\n\n")
                    append(EngineStats.summary())
                    append("\n\n")
                    // this@ProtectionActivity, not this: inside buildString the receiver is the
                    // StringBuilder.
                    append("Tunnel: ").append(SafeWebVpnService.state(this@ProtectionActivity))
                    SafeWebVpnService.failureReason(this@ProtectionActivity)?.let {
                        append(" (").append(it).append(")")
                    }
                    append("\n\n")
                    append(getString(R.string.prot_ad_engine, AdBlock.failures))
                    append('\n')
                    append(AdBlock.heapSummary())
                    if (crash != null) {
                        append("\n\n")
                        append(getString(R.string.prot_last_crash))
                        append('\n')
                        append(crash.takeLast(3000))
                    }
                }
                AlertDialog.Builder(this)
                    .setTitle(R.string.prot_timing_title)
                    .setMessage(message)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.prot_copy_crash) { _, _ ->
                        val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("SafeWeb", message))
                        toast(getString(R.string.prot_copied))
                    }
                    .show()
                true
            }
            card.addView(footer)
            // The measured cost of inspecting a page: 8 ms reads as good, 60 ms as a problem.
            val cost = InspectionCost.label()
            if (cost.isNotEmpty()) {
                card.addView(label(getString(R.string.prot_cost, cost), 12, false, Gravity.END))
            }
        }
        root.addView(card)
    }

    private fun number(value: Int, caption: String): LinearLayout {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        column.addView(label(String.format(Locale.US, "%,d", value), 16, true, Gravity.CENTER))
        column.addView(label(caption, 12, false, Gravity.CENTER))
        return column
    }

    /**
     * The phone-wide filter, first thing on the screen: if it is off he should not have to go
     * looking for the reason.
     */
    private fun vpnSection() {
        val card = card()
        val state = SafeWebVpnService.state(this)
        // The reason is on the row, not only in the summary: a switch that says "could not start"
        // and nothing else is the state this row was in on his phone for hours.
        val reason = SafeWebVpnService.failureReason(this)
        val stateText = (when (state) {
            SafeWebVpnService.STATE_ON -> getString(R.string.safeweb_vpn_state_on)
            SafeWebVpnService.STATE_REPLACED -> getString(R.string.safeweb_vpn_state_replaced)
            SafeWebVpnService.STATE_FAILED -> getString(R.string.safeweb_vpn_state_failed)
            else -> getString(R.string.safeweb_vpn_state_off)
        }) + if (state == SafeWebVpnService.STATE_FAILED && !reason.isNullOrBlank()) "\n$reason" else ""
        card.addView(
            row(getString(R.string.safeweb_vpn_row), stateText) {
                // Every branch says something on screen. A tap that does nothing cannot be
                // diagnosed from a screenshot, and this row failed that way once already.
                try {
                    if (state == SafeWebVpnService.STATE_ON ||
                        state == SafeWebVpnService.STATE_REPLACED ||
                        state == SafeWebVpnService.STATE_FAILED
                    ) {
                        // Turning the phone-wide filter off is the one action on this screen that
                        // must cost the password: without it the switch that closes every app's
                        // route is also the way around the password. A wrong or cancelled entry
                        // leaves the tunnel exactly as it was.
                        askPassword {
                            SafeWebVpnService.stop(this)
                            toast(getString(R.string.safeweb_vpn_stopped))
                            recreate()
                        }
                        return@row
                    }
                    val prepare = android.net.VpnService.prepare(this)
                    if (prepare != null) {
                        toast(getString(R.string.safeweb_vpn_asking))
                        startActivityForResult(prepare, VPN_REQUEST)
                    } else {
                        toast(getString(R.string.safeweb_vpn_starting))
                        SafeWebVpnService.start(this)
                        recreate()
                    }
                } catch (t: Throwable) {
                    toast(getString(R.string.safeweb_vpn_failed, t.javaClass.simpleName))
                }
            }
        )
        // The evidence, where he can reach it while the phone is offline: a plain text screen he
        // can screenshot or copy, written by the tunnel itself.
        card.addView(row(getString(R.string.safeweb_tunnel_log_row), getString(R.string.safeweb_tunnel_log_detail)) {
            showTunnelLog()
        })
        card.addView(
            TextView(this).apply {
                text = getString(R.string.safeweb_vpn_detail)
                setPadding(0, 0, 0, 24)
            }
        )
        root.addView(card)
    }

    private companion object {
        const val VPN_REQUEST = 4201
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VPN_REQUEST && resultCode == RESULT_OK) {
            SafeWebVpnService.start(this)
            recreate()
        }
    }

    /** The tunnel's own log, as a scrollable text he can screenshot or copy. */
    private fun showTunnelLog() {
        val text = TunnelLog.read(this).ifBlank { getString(R.string.safeweb_tunnel_log_empty) }
        val view = TextView(this).apply {
            this.text = text
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(24, 24, 24, 24)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(view) }
        AlertDialog.Builder(this)
            .setTitle(R.string.safeweb_tunnel_log_title)
            .setView(scroll)
            .setPositiveButton(R.string.safeweb_tunnel_log_copy) { _, _ ->
                val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("SafeWeb tunnel log", text))
                toast(getString(R.string.safeweb_tunnel_log_copied))
            }
            .setNeutralButton(R.string.safeweb_tunnel_log_clear) { _, _ ->
                TunnelLog.clear(this)
                toast(getString(R.string.safeweb_tunnel_log_cleared))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun passwordSection() {
        val card = card()
        card.addView(row(getString(R.string.prot_change_password), getString(R.string.prot_password_detail)) {
            changePassword()
        })
        // The countdown period, one setting for every site, one week to one month. It is not
        // a per-site picker: he decides the length once, and each site he waits for uses it.
        card.addView(
            row(
                getString(R.string.prot_countdown),
                getString(R.string.prot_countdown_value, lock.countdownDays()),
            ) {
                askPassword { pickCountdownDays() }
            }
        )
        root.addView(card)
    }

    /** One collapsed row: the count and the nearest deadline, opening the Waiting screen. */
    private fun waitingRow() {
        val waiting = lock.unlistedWaits()
        if (waiting.isEmpty()) return
        val nearest = waiting.first()
        val left = ((nearest.third - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L)
        val card = card()
        card.addView(
            row(
                getString(R.string.prot_waiting_row, waiting.size),
                getString(R.string.prot_waiting_nearest, humanWait(left.toInt())),
            ) {
                startActivity(Intent(this, WaitingActivity::class.java))
            }
        )
        root.addView(card)
    }

    /** The blocked list: his own blocks, with a way to remove each one. */
    private fun blockedSection() {
        val card = card()
        card.addView(label(getString(R.string.prot_blocked_title), 15, true, Gravity.END))
        val blocks = UserBlockList.get(this)
        val entries = blocks.entries()
        if (entries.isEmpty()) {
            card.addView(label(getString(R.string.prot_blocked_empty), 13, false, Gravity.END))
        }
        for (entry in entries) {
            card.addView(
                row(entry.domain, getString(R.string.prot_added, entry.added)) {
                    // Behind the password: removing his own block is opening a site he closed.
                    askPassword {
                        AlertDialog.Builder(this)
                            .setMessage(getString(R.string.prot_remove_confirm, entry.domain))
                            .setPositiveButton(R.string.prot_remove) { _, _ ->
                                blocks.remove(entry.domain)
                                build()
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
            )
        }
        for (problem in blocks.problems()) {
            card.addView(label(problem, 12, false, Gravity.END))
        }
        root.addView(card)
    }

    /** The sites he allowed himself from the block page, each one his to take back. */
    private fun allowedSection() {
        val card = card()
        card.addView(label(getString(R.string.prot_allowed_title), 15, true, Gravity.END))
        val hosts = lock.allowedHosts()
        if (hosts.isEmpty()) {
            card.addView(label(getString(R.string.prot_allowed_empty), 13, false, Gravity.END))
        }
        val byReview = lock.reviewOpenedHosts()
        for (host in hosts) {
            card.addView(
                row(
                    host,
                    getString(
                        if (host in byReview) R.string.prot_allowed_review_detail
                        else R.string.prot_allowed_detail
                    )
                ) {
                    AlertDialog.Builder(this)
                        .setMessage(getString(R.string.prot_allowed_remove_confirm, host))
                        .setPositiveButton(R.string.prot_remove) { _, _ ->
                            lock.removeAllowed(host)
                            build()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            )
        }
        root.addView(card)
    }

    /** Words he adds: behind the password, typed twice, counted and never shown again. */
    private fun wordsSection() {
        val card = card()
        val terms = UserTermList.get(this)
        card.addView(label(getString(R.string.prot_words_title), 15, true, Gravity.END))
        card.addView(label(getString(R.string.prot_words_count, terms.count()), 13, false, Gravity.END))
        if (terms.tampered) {
            card.addView(label(getString(R.string.prot_words_tampered), 12, false, Gravity.END))
        }
        card.addView(row(getString(R.string.prot_words_add), getString(R.string.prot_words_add_detail)) {
            addWord(terms)
        })
        root.addView(card)
    }

    /**
     * No password: adding a word only ever closes more, and he put the rule plainly. A password
     * belongs on the actions that open something, not on the ones that close it.
     */
    private fun addWord(terms: UserTermList) {
        addWordNow(terms)
    }

    private fun addWordNow(terms: UserTermList) {
        val first = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT }
        val second = EditText(this).apply { inputType = InputType.TYPE_CLASS_TEXT }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(first)
            addView(second)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.prot_words_add)
            .setMessage(R.string.prot_words_twice)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val a = first.text.toString()
                val b = second.text.toString()
                if (a.isBlank() || a != b) {
                    toast(getString(R.string.prot_words_mismatch))
                    return@setPositiveButton
                }
                terms.add(a)
                build()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Asks for the current password, then the new one twice: a typo here is a lockout. */
    private fun changePassword() {
        val current = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.prot_password_current)
        }
        val first = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.prot_password_new)
        }
        val second = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.prot_password_again)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(current)
            addView(first)
            addView(second)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.prot_change_password)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val a = first.text.toString()
                if (a.isBlank() || a != second.text.toString()) {
                    toast(getString(R.string.prot_words_mismatch))
                    return@setPositiveButton
                }
                val changed = lock.changePassword(current.text.toString(), a)
                toast(getString(if (changed) R.string.prot_password_changed else R.string.prot_password_wrong))
                build()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Runs [onOk] when the password is accepted. With no password set it refuses instead: the
     * screen still opens, because that is how the first password gets set, but every row that
     * weakens the lock stays shut until one exists. Setting or changing the password does not
     * come through here, so that row keeps working.
     */
    private fun askPassword(onOk: () -> Unit) {
        if (!lock.hasPassword()) {
            toast(getString(R.string.safeweb_no_password_set))
            return
        }
        val field = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.prot_password)
            .setView(field)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                when (lock.attemptPassword(field.text.toString())) {
                    is LockState.Attempt.Ok -> onOk()
                    is LockState.Attempt.Wrong -> toast(getString(R.string.prot_password_wrong))
                    is LockState.Attempt.Locked -> toast(getString(R.string.waiting_locked))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * The unlisted wait is a choice from a fixed list, an hour to a week. The default is six
     * hours: long enough that a link somebody sends cannot open a page in the moment he taps
     * it, short enough that a site he actually wants opens the same day.
     */
    private fun pickUnlistedWait() {
        val values = listOf(60, 360, 1440, 4320, 10080)
        val labels = values.map { humanWait(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.prot_unlisted_wait)
            .setItems(labels) { _, which ->
                lock.setUnlistedWaitMinutes(values[which])
                build()
            }
            .setMessage(getString(R.string.prot_current, humanWait(lock.unlistedWaitMinutes())))
            .show()
    }

    /** A wait length in the unit a person would say it in. */
    private fun humanWait(minutes: Int): String = when {
        minutes == 60 -> getString(R.string.prot_hour_one)
        minutes == 1440 -> getString(R.string.prot_day_one)
        minutes == 10080 -> getString(R.string.prot_week)
        minutes >= 1440 -> getString(R.string.prot_days, Math.ceil(minutes / 1440.0).toInt())
        minutes > 60 -> getString(R.string.prot_hours, Math.ceil(minutes / 60.0).toInt())
        else -> getString(R.string.prot_minutes, minutes)
    }

    // ---- small helpers ---------------------------------------------------------------

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12)
        }
        // From the theme, so a dark Protection screen is dark: the drawable it used to name
        // carried a hardcoded white inner shape.
        val attrs = obtainStyledAttributes(intArrayOf(R.attr.cardBackground))
        background = attrs.getDrawable(0)
        attrs.recycle()
    }

    /**
     * What the browser has downloaded, and the way into the screen that shows it. He could not
     * find his own downloads at all: the file went to the phone's Downloads folder and the
     * browser showed nothing, so the count is here and the list is one tap away.
     */
    private fun downloadsCard() {
        val records = com.safeweb.browser.download.DownloadStore(this).all()
        val running = records.count {
            it.state == com.safeweb.browser.download.DownloadRecord.State.RUNNING ||
                    it.state == com.safeweb.browser.download.DownloadRecord.State.QUEUED
        }
        val finished = records.count { it.state == com.safeweb.browser.download.DownloadRecord.State.DONE }
        val card = card()
        card.addView(
            row(
                getString(R.string.safeweb_downloads_title),
                if (records.isEmpty()) getString(R.string.safeweb_downloads_empty)
                else getString(R.string.safeweb_downloads_summary, running, finished),
            ) {
                startActivity(
                    Intent(
                        this,
                        com.cookiegames.smartcookie.download.DownloadActivity::class.java,
                    )
                )
            }
        )
        root.addView(card)
    }

    private fun row(title: String, detail: String, onClick: () -> Unit): LinearLayout {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            setPadding(0, dp(10), 0, dp(10))
            // Full width, or the tap target is only as wide as the text and a tap beside it
            // lands on the card and does nothing, which reads as a row that is plain text.
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        container.addView(label(title, 15, false, Gravity.END))
        container.addView(label(detail, 12, false, Gravity.END))
        return container
    }

    private fun label(text: String, sizeSp: Int, bold: Boolean, gravity: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = sizeSp.toFloat()
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        this.gravity = gravity
    }

    /** A plain number field, clamped to the range, because the range is the point. */
    private fun pickCountdownDays() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(lock.countdownDays().toString())
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.prot_countdown)
            .setMessage(R.string.prot_countdown_detail)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                lock.setCountdownDays(input.text.toString().toIntOrNull() ?: lock.countdownDays())
                toast(getString(R.string.prot_countdown_value, lock.countdownDays()))
                recreate()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun now(): String = SimpleDateFormat("HH:mm", Locale.US).format(Date())

    private fun toast(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
