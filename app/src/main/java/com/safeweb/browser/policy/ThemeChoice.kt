package com.safeweb.browser.policy

import android.content.Context
import android.content.res.Configuration
import com.cookiegames.smartcookie.R

/**
 * Which theme a hand-built screen should use.
 *
 * The app applies the stored choice (or follows the phone) once, in BrowserApp, through
 * AppCompatDelegate. That means the resource configuration already says night or not by the
 * time any activity starts, so this reads the configuration instead of re-deriving the
 * preference: one source of truth, and a screen cannot disagree with the window around it.
 *
 * Black is the one thing the configuration cannot say, because it is the same night mode
 * with a different surface, so it is read from the stored value.
 */
object ThemeChoice {

    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    /** The keys UserPreferences writes: "theme_follow_system" and "Theme" as an int. */
    fun followsSystem(context: Context): Boolean =
            context.getSharedPreferences("settings", 0).getBoolean("theme_follow_system", true)

    fun storedTheme(context: Context): Int =
            context.getSharedPreferences("settings", 0).getInt("Theme", 0)

    fun style(context: Context): Int {
        if (!isNight(context)) return R.style.Theme_SettingsTheme
        val black = !followsSystem(context) && storedTheme(context) == 2
        return if (black) R.style.Theme_SettingsTheme_Black else R.style.Theme_SettingsTheme_Dark
    }
}
