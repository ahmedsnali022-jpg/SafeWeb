package com.cookiegames.smartcookie.settings.fragment

import android.content.Intent
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.cookiegames.smartcookie.R
import com.safeweb.browser.policy.ProtectionActivity


class SettingsFragment : PreferenceFragmentCompat() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, s: String?) {
        addPreferencesFromResource(R.xml.preferences_headers)

        // SafeWeb: Protection is an activity, so the row starts it by class. A preference
        // <intent> with only a target class parses to an empty Intent, which is what threw
        // ActivityNotFoundException on this row; an explicit component cannot do that.
        findPreference<Preference>(PROTECTION)?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), ProtectionActivity::class.java))
            true
        }
    }

    companion object {
        private const val PROTECTION = "protection"
    }
}
