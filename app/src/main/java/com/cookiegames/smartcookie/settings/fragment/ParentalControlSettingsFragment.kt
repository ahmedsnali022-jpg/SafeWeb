package com.cookiegames.smartcookie.settings.fragment

import android.app.Activity
import android.content.Context.MODE_PRIVATE
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.browser.PasswordChoice
import com.cookiegames.smartcookie.browser.SiteBlockChoice
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.dialog.BrowserDialog
import com.cookiegames.smartcookie.dialog.BrowserDialog.setDialogSize
import com.cookiegames.smartcookie.extensions.withSingleChoiceItems
import com.cookiegames.smartcookie.preference.UserPreferences
import com.cookiegames.smartcookie.settings.activity.SettingsActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.safeweb.browser.policy.DomainPolicy
import com.safeweb.browser.policy.LockState
import javax.inject.Inject

/**
 * The general settings of the app.
 */
class ParentalControlSettingsFragment : AbstractSettingsFragment() {

    @Inject lateinit var userPreferences: UserPreferences

    private lateinit var proxyChoices: Array<String>

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.preference_parents)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        injector.inject(this)

        proxyChoices = resources.getStringArray(R.array.blocked_sites)
        var fullName: String
        if(userPreferences.siteBlockChoice == SiteBlockChoice.BLACKLIST){
            fullName = getText(R.string.only_allow_sites).toString()
        }
        else if(userPreferences.siteBlockChoice == SiteBlockChoice.NONE){
            fullName = getText(R.string.none).toString()
        }
        else{
            fullName = getText(R.string.block_all_sites).toString()
        }

        clickableDynamicPreference(
                preference = SETTINGS_SITE_BLOCK,
                summary = fullName,
                onClick = ::showSiteBlockPicker
        )
        clickableDynamicPreference(
                preference = SETTINGS_PASSWORD,
                summary = userPreferences.passwordChoice.toSummary(),
                onClick = ::showPasswordPicker
        )

        // SafeWeb: the allowlist is always on, so these are the only knobs that exist.
        val lock = LockState.get(requireContext())
        clickableDynamicPreference(
                preference = SETTINGS_LOCKGRAM_STATUS,
                summary = safewebPolicySummary(),
                onClick = { }
        )
        clickableDynamicPreference(
                preference = SETTINGS_LOCKGRAM_PASSWORD,
                summary = if (lock.hasPassword()) getString(R.string.safeweb_change_password)
                          else getString(R.string.safeweb_set_password),
                onClick = { updater -> showSafewebPassword(lock, updater) }
        )
        clickableDynamicPreference(
                preference = SETTINGS_LOCKGRAM_PENDING,
                summary = pendingSummary(lock),
                onClick = { showPendingSites(lock) }
        )
        clickableDynamicPreference(
                preference = SETTINGS_LOCKGRAM_COUNTDOWN,
                summary = waitSummary(lock),
                onClick = { updater -> showWaitPicker(lock, updater) }
        )
        switchPreference(
                preference = SETTINGS_WORDS_ENABLED,
                isChecked = userPreferences.wordFilterEnabled,
                onCheckChange = { userPreferences.wordFilterEnabled = it }
        )
        switchPreference(
                preference = SETTINGS_WORDS_MEDIUM,
                isChecked = userPreferences.wordFilterMedium,
                onCheckChange = { userPreferences.wordFilterMedium = it }
        )
        clickableDynamicPreference(
                preference = SETTINGS_WORDS_CUSTOM,
                summary = customWordsSummary(),
                onClick = { updater -> showCustomWords(updater) }
        )

        // SafeWeb: this screen is the lock itself. It opens with the password, and the first
        // time there is none it opens so he can set one. The old plaintext flag is gone: a
        // preference that defaulted to "no password" was the hole.
        gateParentalControls(lock)
    }

    /**
     * The settings behind this screen decide what opens and for how long, so they open
     * only with the password. When there is none yet the screen stays open, because that
     * is where he sets the first one.
     */
    private fun gateParentalControls(lock: LockState) {
        if (!lock.hasPassword()) {
            Toast.makeText(activity, R.string.safeweb_set_password_first, Toast.LENGTH_LONG).show()
            return
        }
        val locked = lock.passwordLockRemaining()
        if (locked > 0) {
            MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.safeweb_lockout_title)
                    .setMessage(getString(R.string.safeweb_lockout_message, "${(locked / 60_000) + 1} min"))
                    .setCancelable(false)
                    .setNegativeButton(R.string.action_back) { _, _ -> activity?.finish() }
                    .show()
            return
        }
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
        val input = dialogView.findViewById<EditText>(R.id.dialog_edit_text)
        input.setHint(R.string.safeweb_password_hint)
        val dialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_enter_password)
                .setView(dialogView)
                .setCancelable(false)
                .setNegativeButton(R.string.action_back) { _, _ -> activity?.finish() }
                .setPositiveButton(R.string.action_ok, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (val attempt = lock.attemptPassword(input.text.toString())) {
                    is LockState.Attempt.Ok -> dialog.dismiss()
                    is LockState.Attempt.Wrong -> {
                        input.setText("")
                        dialog.setMessage(getString(R.string.safeweb_tries_left, attempt.triesLeft))
                    }
                    is LockState.Attempt.Locked -> {
                        dialog.setMessage(getString(R.string.safeweb_lockout_message, "${(attempt.remainingMs / 60_000) + 1} min"))
                        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    }
                }
            }
        }
        dialog.show()
    }

    /**
     * Runs [then] only after the right password, with the same wait after five wrong tries
     * as everywhere else in the app.
     */
    private fun requirePassword(lock: LockState, then: () -> Unit) {
        if (!lock.hasPassword()) {
            then()
            return
        }
        val locked = lock.passwordLockRemaining()
        if (locked > 0) {
            MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.safeweb_lockout_title)
                    .setMessage(getString(R.string.safeweb_lockout_message, "${(locked / 60_000) + 1} min"))
                    .setPositiveButton(R.string.action_ok, null)
                    .show()
            return
        }
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
        val input = dialogView.findViewById<EditText>(R.id.dialog_edit_text)
        input.setHint(R.string.safeweb_password_hint)
        val dialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_enter_password)
                .setView(dialogView)
                .setPositiveButton(R.string.action_ok, null)
                .setNegativeButton(R.string.action_back, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (val attempt = lock.attemptPassword(input.text.toString())) {
                    is LockState.Attempt.Ok -> {
                        dialog.dismiss()
                        then()
                    }
                    is LockState.Attempt.Wrong -> {
                        input.setText("")
                        dialog.setMessage(getString(R.string.safeweb_tries_left, attempt.triesLeft))
                    }
                    is LockState.Attempt.Locked -> {
                        dialog.setMessage(getString(R.string.safeweb_lockout_message, "${(attempt.remainingMs / 60_000) + 1} min"))
                        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    }
                }
            }
        }
        dialog.show()
    }

    /** The count comes from the one list the scorer reads, never from the dialog's own state. */
    private fun customWordsSummary(): String {
        val count = com.safeweb.browser.policy.UserTermList.get(requireContext()).count()
        return when (count) {
            0 -> getString(R.string.safeweb_words_custom_none)
            1 -> getString(R.string.safeweb_words_custom_count_one)
            else -> getString(R.string.safeweb_words_custom_count, count)
        }
    }

    /** His own words, one per line. The word filter closes the page, it never blacklists the site. */
    private fun showCustomWords(updater: SummaryUpdater) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
        val editText = view.findViewById<EditText>(R.id.dialog_edit_text)
        editText.setHint(R.string.safeweb_words_custom_hint)
        editText.setSingleLine(false)
        editText.minLines = 3
        editText.inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
        // Never repopulate the field from the list: the words are stored folded and hidden, so
        // showing them back would be showing him something he cannot remove.
        editText.setText("")
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_words_custom_dialog_title)
                .setMessage(R.string.safeweb_words_custom_help)
                .setView(view)
                .setPositiveButton(R.string.safeweb_words_save) { _, _ ->
                    val list = com.safeweb.browser.policy.UserTermList.get(requireContext())
                    editText.text.toString()
                            .split('\n', ',', '\u060C')
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .forEach { list.add(it) }
                    updater.updateSummary(customWordsSummary())
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun pendingSummary(lock: LockState): String {
        val pending = lock.pendingCountdowns()
        return if (pending.isEmpty()) getString(R.string.safeweb_pending_none)
        else getString(R.string.safeweb_pending_count, pending.size)
    }

    /** Every site sitting in a countdown, with its timing, and a way to make the block final. */
    private fun showPendingSites(lock: LockState) {
        val pending = lock.pendingCountdowns()
        if (pending.isEmpty()) {
            Toast.makeText(activity, R.string.safeweb_pending_none, Toast.LENGTH_SHORT).show()
            return
        }
        val items = pending.map { (host, ms) ->
            getString(R.string.safeweb_pending_item, host, remainingText(ms))
        }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_pending_title)
                .setItems(items) { _, which ->
                    val host = pending[which].first
                    val actions = arrayOf(
                            getString(R.string.safeweb_pending_cancel),
                            getString(R.string.safeweb_block_permanent_confirm))
                    MaterialAlertDialogBuilder(requireContext())
                            .setTitle(host)
                            .setItems(actions) { _, choice ->
                                when (choice) {
                                    0 -> {
                                        // Off the waiting list, and still blocked.
                                        lock.cancelEntry(host)
                                        Toast.makeText(activity, R.string.safeweb_pending_cancelled, Toast.LENGTH_SHORT).show()
                                    }
                                    else -> MaterialAlertDialogBuilder(requireContext())
                                            .setTitle(R.string.safeweb_block_permanent_title)
                                            .setMessage(getString(R.string.safeweb_block_permanent_message, host))
                                            .setPositiveButton(R.string.safeweb_block_permanent_confirm) { _, _ ->
                                                lock.blockPermanently(host)
                                            }
                                            .setNegativeButton(android.R.string.cancel, null)
                                            .show()
                                }
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun remainingText(ms: Long): String {
        val minutes = (ms / 60_000L).coerceAtLeast(1L)
        val days = (minutes / (24 * 60)).toInt()
        val hours = ((minutes % (24 * 60)) / 60).toInt()
        if (java.util.Locale.getDefault().language == "ar") {
            return when {
                days > 0 && hours > 0 -> "$days يوم و$hours ساعة"
                days > 0 -> "$days يوم"
                hours > 0 -> "$hours ساعة"
                else -> "$minutes دقيقة"
            }
        }
        return when {
            days > 0 && hours > 0 -> "$days d $hours h"
            days > 0 -> "$days d"
            hours > 0 -> "$hours h"
            else -> "$minutes min"
        }
    }

    private fun passwordDialog() {
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
        val editText = dialogView.findViewById<EditText>(R.id.dialog_edit_text)

        editText.setHint(R.string.enter_password)

        val editorDialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.enter_password)
                .setView(dialogView)
                .setCancelable(false)
                .setNegativeButton(R.string.action_back) { dialog, which ->
                    //listener.onClick(editText.getText().toString());
                    val settings = Intent(activity, SettingsActivity::class.java)
                    settings.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP
                    startActivity(settings)
                }
                .setPositiveButton(R.string.action_ok
                ) { _, _ ->
                    //listener.onClick(editText.getText().toString());
                    if (editText.text.toString() != userPreferences.passwordText){
                        val duration = Toast.LENGTH_SHORT
                        val toast = Toast.makeText(activity, resources.getString(R.string.wrong_password), duration)
                        toast.show()
                        passwordDialog()
                    }
                }

        val dialog = editorDialog.show()
        setDialogSize(requireContext(), dialog)
    }

    private fun SiteBlockChoice.toSummary(): String {
        val stringArray = resources.getStringArray(R.array.blocked_sites)
        return when (this) {
            SiteBlockChoice.NONE -> stringArray[0]
            SiteBlockChoice.WHITELIST -> userPreferences.siteBlockNames
            SiteBlockChoice.BLACKLIST -> userPreferences.siteBlockNames
        }
    }

    private fun showSiteBlockPicker(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.block_sites_title)
            val stringArray = resources.getStringArray(R.array.blocked_sites)
            val values = SiteBlockChoice.values().map {
                Pair(it, when (it) {
                    SiteBlockChoice.NONE -> stringArray[0]
                    SiteBlockChoice.WHITELIST -> stringArray[1]
                    SiteBlockChoice.BLACKLIST -> stringArray[2]
                })
            }
            withSingleChoiceItems(values, userPreferences.siteBlockChoice) {
                updateSiteBlockChoice(it, activity as Activity, summaryUpdater)
            }
            setPositiveButton(R.string.action_ok, null)
        }
    }

    private fun updateSiteBlockChoice(choice: SiteBlockChoice, activity: Activity, summaryUpdater: SummaryUpdater) {
        if (choice == SiteBlockChoice.WHITELIST || choice == SiteBlockChoice.BLACKLIST) {
            showManualSiteBlockPicker(activity, summaryUpdater, choice)
        }

        userPreferences.siteBlockChoice = choice
        summaryUpdater.updateSummary(choice.toSummary())
    }

    private fun showManualSiteBlockPicker(activity: Activity, summaryUpdater: SummaryUpdater, choice: SiteBlockChoice) {
        val v = activity.layoutInflater.inflate(R.layout.site_block, null)
        val blockedSites = v.findViewById<TextView>(R.id.siteBlock)
        // Limit the number of characters since the port needs to be of type int
        // Use input filters to limit the EditText length and determine the max
        // length by using length of integer MAX_VALUE
        val maxCharacters = Integer.MAX_VALUE.toString().length

        blockedSites.text = userPreferences.siteBlockNames

        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.block_sites)
            setView(v)
            setPositiveButton(R.string.action_ok) { _, _ ->
                val proxyHost = blockedSites.text.toString()
                userPreferences.siteBlockNames = proxyHost
                if(choice.toString() == "BLACKLIST"){
                    summaryUpdater.updateSummary(getText(R.string.only_allow_sites).toString())
                }
                else{
                    summaryUpdater.updateSummary(getText(R.string.block_all_sites).toString())
                }

            }
        }
    }

    private fun PasswordChoice.toSummary(): String {
        val stringArray = resources.getStringArray(R.array.password_set_array)
        return when (this) {
            PasswordChoice.NONE -> stringArray[0]
            PasswordChoice.CUSTOM -> stringArray[1]
        }
    }

    private fun showPasswordPicker(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.enter_password)
            val stringArray = resources.getStringArray(R.array.password_set_array)
            val values = PasswordChoice.values().map {
                Pair(it, when (it) {
                    PasswordChoice.NONE -> stringArray[0]
                    PasswordChoice.CUSTOM -> resources.getString(R.string.enter_password)
                })
            }
            withSingleChoiceItems(values, userPreferences.passwordChoice) {
                updatePasswordChoice(it, activity as Activity, summaryUpdater)
            }
            setPositiveButton(R.string.action_ok, null)
        }
    }

    private fun updatePasswordChoice(choice: PasswordChoice, activity: Activity, summaryUpdater: SummaryUpdater) {
        if (choice == PasswordChoice.CUSTOM) {
            showPasswordTextPicker(activity, summaryUpdater)

            val prefs: SharedPreferences = activity.getSharedPreferences("com.cookiegames.smartcookie", MODE_PRIVATE)

            val editor: SharedPreferences.Editor = prefs.edit()
            editor.putBoolean("noPassword", false)
            editor.apply()
        }
        else{
            val prefs: SharedPreferences = activity.getSharedPreferences("com.cookiegames.smartcookie", MODE_PRIVATE)

            val editor: SharedPreferences.Editor = prefs.edit()
            editor.putBoolean("noPassword", true)
            editor.apply()

            summaryUpdater.updateSummary(resources.getString(R.string.none))
        }

        userPreferences.passwordChoice = choice
        summaryUpdater.updateSummary(choice.toSummary())
    }

    private fun showPasswordTextPicker(activity: Activity, summaryUpdater: SummaryUpdater) {
        val v = activity.layoutInflater.inflate(R.layout.password, null)
        val passwordText = v.findViewById<TextView>(R.id.password)

        // Limit the number of characters since the port needs to be of type int
        // Use input filters to limit the EditText length and determine the max
        // length by using length of integer MAX_VALUE
        val maxCharacters = Integer.MAX_VALUE.toString().length

        passwordText.text = userPreferences.passwordText

        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.enter_password)
            setView(v)
            setPositiveButton(R.string.action_ok) { _, _ ->
            val passwordCode = passwordText.text.toString()
            userPreferences.passwordText = passwordCode
        }
    }
    }


    private fun safewebPolicySummary(): String {
        return when (val state = DomainPolicy.state(requireContext())) {
            is DomainPolicy.PolicyState.Ready -> getString(
                    R.string.safeweb_policy_ready,
                    state.policy.allowCount,
                    state.policy.hardBlockCount,
                    state.policy.essentialsCount,
                    state.policy.sharedHostingCount,
                    DomainPolicy.stamp()
            )
            is DomainPolicy.PolicyState.Failed -> getString(R.string.safeweb_policy_failed, state.reason)
            else -> getString(R.string.safeweb_policy_failed, "loading")
        }
    }

    private fun showSafewebPassword(lock: LockState, updater: SummaryUpdater) {
        if (!lock.hasPassword()) {
            askNewPassword(lock, "") { updater.updateSummary(getString(R.string.safeweb_change_password)) }
            return
        }
        // Changing it needs the old one: a phone left open on this screen must not be
        // handed over with a new password on it.
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
        val input = dialogView.findViewById<EditText>(R.id.dialog_edit_text)
        input.setHint(R.string.safeweb_password_hint)
        val dialog = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_enter_password)
                .setView(dialogView)
                .setNegativeButton(R.string.action_back, null)
                .setPositiveButton(R.string.action_ok, null)
                .create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val old = input.text.toString()
                when (val attempt = lock.attemptPassword(old)) {
                    is LockState.Attempt.Ok -> {
                        dialog.dismiss()
                        askNewPassword(lock, old) { updater.updateSummary(getString(R.string.safeweb_change_password)) }
                    }
                    is LockState.Attempt.Wrong -> {
                        input.setText("")
                        dialog.setMessage(getString(R.string.safeweb_tries_left, attempt.triesLeft))
                    }
                    is LockState.Attempt.Locked -> {
                        dialog.setMessage(getString(R.string.safeweb_lockout_message, "${(attempt.remainingMs / 60_000) + 1} min"))
                        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    }
                }
            }
        }
        dialog.show()
    }

    /** The new password, entered twice, then written with the old one as the key. */
    private fun askNewPassword(lock: LockState, oldPassword: String, onSet: () -> Unit) {
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
        val input = dialogView.findViewById<EditText>(R.id.dialog_edit_text)
        input.setHint(R.string.safeweb_password_hint)
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_set_password)
                .setView(dialogView)
                .setPositiveButton(R.string.action_ok) { _, _ ->
                    val password = input.text.toString()
                    if (password.isEmpty()) {
                        Toast.makeText(activity, R.string.safeweb_wrong_password, Toast.LENGTH_SHORT).show()
                    } else if (lock.changePassword(oldPassword, password)) {
                        Toast.makeText(activity, R.string.safeweb_password_set, Toast.LENGTH_SHORT).show()
                        onSet()
                    } else {
                        Toast.makeText(activity, R.string.safeweb_wrong_password, Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(R.string.action_back, null)
                .show()
    }

    private fun waitSummary(lock: LockState): String {
        val weeks = lock.countdownMinutes() / (7 * 24 * 60)
        return when (weeks) {
            1 -> getString(R.string.safeweb_wait_one_week)
            2 -> getString(R.string.safeweb_wait_two_weeks)
            3 -> getString(R.string.safeweb_wait_three_weeks)
            else -> getString(R.string.safeweb_wait_one_month)
        }
    }

    private fun showWaitPicker(lock: LockState, updater: SummaryUpdater) {
        val labels = arrayOf(
                getString(R.string.safeweb_wait_one_week),
                getString(R.string.safeweb_wait_two_weeks),
                getString(R.string.safeweb_wait_three_weeks),
                getString(R.string.safeweb_wait_one_month))
        val weeks = intArrayOf(1, 2, 3, 4)
        val current = weeks.indexOfFirst { it == lock.countdownMinutes() / (7 * 24 * 60) }
        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.safeweb_wait_title)
            setSingleChoiceItems(labels, if (current < 0) 3 else current) { dialog, which ->
                dialog.dismiss()
                val wanted = weeks[which] * 7 * 24 * 60
                // A shorter wait is an easier wait, so it needs the password. A longer one
                // does not: making it stricter never needs permission.
                if (wanted < lock.countdownMinutes()) {
                    requirePassword(lock) {
                        lock.setCountdownMinutes(wanted)
                        updater.updateSummary(waitSummary(lock))
                    }
                } else {
                    lock.setCountdownMinutes(wanted)
                    updater.updateSummary(waitSummary(lock))
                }
            }
            setNegativeButton(R.string.action_cancel, null)
        }
    }

    private fun showSafewebMinutes(lock: LockState, updater: SummaryUpdater, countdown: Boolean) {
        val options = if (countdown) intArrayOf(7, 14, 21, 30).map { it * 24 * 60 }.toIntArray()
                      else intArrayOf(5, 10, 15, 30)
        val labels = options.map {
            if (countdown) getString(R.string.safeweb_days, it / (24 * 60))
            else getString(R.string.safeweb_minutes, it)
        }.toTypedArray()
        val current = if (countdown) lock.countdownMinutes() else lock.passMinutes()
        val checked = options.indexOf(current).let { if (it < 0) 0 else it }
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(if (countdown) R.string.safeweb_countdown_length else R.string.safeweb_pass_length)
                .setSingleChoiceItems(labels, checked) { dialog, which ->
                    if (countdown) lock.setCountdownMinutes(options[which]) else lock.setPassMinutes(options[which])
                    updater.updateSummary(labels[which])
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.action_back, null)
                .show()
    }

    companion object {
        private const val SETTINGS_SITE_BLOCK = "siteblock"
        private const val SETTINGS_PASSWORD = "password"
        private const val SETTINGS_LOCKGRAM_STATUS = "safeweb_policy_status"
        private const val SETTINGS_LOCKGRAM_PASSWORD = "safeweb_password"
        private const val SETTINGS_WORDS_ENABLED = "safeweb_words_enabled"
        private const val SETTINGS_WORDS_MEDIUM = "safeweb_words_medium"
        private const val SETTINGS_WORDS_CUSTOM = "safeweb_words_custom"
        private const val SETTINGS_LOCKGRAM_PENDING = "safeweb_pending"
        private const val SETTINGS_LOCKGRAM_COUNTDOWN = "safeweb_countdown"
        private const val SETTINGS_LOCKGRAM_PASS = "safeweb_pass"
    }
}
