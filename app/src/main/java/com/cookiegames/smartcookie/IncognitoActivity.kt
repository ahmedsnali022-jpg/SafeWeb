package com.cookiegames.smartcookie

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Menu
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.CookieSyncManager
import com.cookiegames.smartcookie.browser.activity.BrowserActivity
import io.reactivex.Completable


class IncognitoActivity : BrowserActivity() {

    override fun provideThemeOverride(): Int? = R.style.Theme_DarkTheme

    @Suppress("DEPRECATION") // TaskDescription(String, Int) below; the Builder needs API 33.
    override fun onCreate(savedInstanceState: Bundle?) {
        // The recents thumbnail and screenshots show nothing of a private page. This
        // also means he cannot screenshot a private tab to report a bug; that trade is
        // deliberate and named in the PR for review.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
        // Wipe before any tab exists: a previous private session killed from recents
        // or by the system never ran its exit wipe, and its cookies/cache/storage must
        // not be readable by this session. Reopening a live session reorders this
        // activity to the front instead of recreating it, so a running session is
        // never wiped under him. Preferences are not injected yet, so the one value
        // needed is read from the same store UserPreferences uses.
        val cookiesWereAccepted =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ||
                getSharedPreferences("settings", Context.MODE_PRIVATE)
                    .getBoolean("incognitocookies", false)
        com.safeweb.browser.privacy.PrivateSession.wipe(
            context = applicationContext,
            webViews = emptyList(),
            cookiesWereAccepted = cookiesWereAccepted,
        )
        super.onCreate(savedInstanceState)
        // The task in recents says what it is, with the private icon, instead of
        // looking like another normal SafeWeb window.
        runCatching {
            setTaskDescription(
                ActivityManager.TaskDescription(
                    getString(R.string.private_mode_label),
                    R.drawable.incognito_mode,
                )
            )
        }
    }

    @Suppress("DEPRECATION")
    public override fun updateCookiePreference(): Completable = Completable.fromAction {
        val cookieManager = CookieManager.getInstance()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            CookieSyncManager.createInstance(this@IncognitoActivity)
        }
        if (DeviceCapabilities.FULL_INCOGNITO.isSupported) {
            cookieManager.setAcceptCookie(userPreferences.cookiesEnabled)
        } else {
            cookieManager.setAcceptCookie(userPreferences.incognitoCookiesEnabled)
        }
    }



    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        return false
    }

    @Suppress("RedundantOverride")
    override fun onNewIntent(intent: Intent) {
        handleNewIntent(intent)
        super.onNewIntent(intent)
    }

    @Suppress("RedundantOverride")
    override fun onPause() = super.onPause() // saveOpenTabs();

    override fun updateHistory(title: String?, url: String) = Unit // addItemToHistory(title, url)

    override fun isIncognito() = true

    override fun closeActivity() = closeDrawers(this::closeBrowser)

    companion object {
        /**
         * Creates the intent with which to launch the activity. Adds the reorder to front flag.
         */
        fun createIntent(context: Context, uri: Uri? = null) = Intent(context, IncognitoActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            data = uri
        }
    }
}
