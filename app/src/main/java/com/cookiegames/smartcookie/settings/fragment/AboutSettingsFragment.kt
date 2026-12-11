/*
 * Copyright 2014 A.C.R. Development
 */
package com.cookiegames.smartcookie.settings.fragment

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.webkit.WebViewCompat
import com.cookiegames.smartcookie.BuildConfig
import com.cookiegames.smartcookie.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder


class AboutSettingsFragment : AbstractSettingsFragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        var webview = resources.getString(R.string.unknown)

        context?.let {
            WebViewCompat.getCurrentWebViewPackage(it)?.versionName?.let {
                webview = it
           }
        }


        clickablePreference(
                preference = SETTINGS_VERSION,
                summary = BuildConfig.BUILD_LABEL,
                onClick = { }
        )

        clickablePreference(
                preference = WEBVIEW_VERSION,
                summary = webview,
                onClick = { }
        )

        val sharePref: androidx.preference.Preference? = findPreference(SETTINGS_SHARE_CRASH)
        sharePref?.setOnPreferenceClickListener {
            shareCrashLog()
            true
        }

        val aboutPref: androidx.preference.Preference? = findPreference(SETTINGS_VERSION)
        aboutPref!!.setOnPreferenceClickListener {
            val builder = MaterialAlertDialogBuilder(requireContext())
            builder.setTitle("SafeWeb " + BuildConfig.BUILD_LABEL)
            builder.setMessage(getString(R.string.about_whats_new))


            builder.setPositiveButton(resources.getString(R.string.action_ok)){ dialogInterface, which ->

            }
            val alertDialog: AlertDialog = builder.create()
            alertDialog.setCancelable(false)
            alertDialog.show()
            true
        }

    }

    /** The crash log, shared through whatever he uses to send it. */
    private fun shareCrashLog() {
        val context = context ?: return
        val log = com.safeweb.browser.CrashLog.text(context)
        if (log.isEmpty()) {
            android.widget.Toast.makeText(context, R.string.about_share_crash_empty, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_SUBJECT, "SafeWeb " + BuildConfig.BUILD_LABEL)
            putExtra(android.content.Intent.EXTRA_TEXT, log)
        }
        startActivity(android.content.Intent.createChooser(send, getString(R.string.about_share_crash_chooser)))
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.preference_about)
    }

    companion object {
        private const val SETTINGS_VERSION = "pref_version"
        private const val WEBVIEW_VERSION = "pref_webview"
        private const val SETTINGS_SHARE_CRASH = "pref_share_crash"
    }
}
