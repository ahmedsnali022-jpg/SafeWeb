package com.cookiegames.smartcookie

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Build
import android.webkit.WebView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.cookiegames.smartcookie.database.bookmark.BookmarkRepository
import com.cookiegames.smartcookie.device.BuildInfo
import com.cookiegames.smartcookie.device.BuildType
import com.cookiegames.smartcookie.di.AppComponent
import com.cookiegames.smartcookie.di.DaggerAppComponent
import com.cookiegames.smartcookie.di.DatabaseScheduler
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.log.Logger
import com.cookiegames.smartcookie.preference.DeveloperPreferences
import com.cookiegames.smartcookie.utils.MemoryLeakUtils
import com.cookiegames.smartcookie.utils.installMultiDex
import com.google.android.material.color.DynamicColors
import io.reactivex.Scheduler
import io.reactivex.Single
import io.reactivex.plugins.RxJavaPlugins
import javax.inject.Inject
import kotlin.system.exitProcess

class BrowserApp : Application() {


    @Inject internal lateinit var developerPreferences: DeveloperPreferences
    @Inject internal lateinit var bookmarkModel: BookmarkRepository
    @Inject @field:DatabaseScheduler internal lateinit var databaseScheduler: Scheduler
    @Inject internal lateinit var logger: Logger
    @Inject internal lateinit var buildInfo: BuildInfo

    lateinit var applicationComponent: AppComponent

    /** Held so the preference listeners are not collected: a weak reference would go quiet. */
    private val vaultListeners =
        ArrayList<android.content.SharedPreferences.OnSharedPreferenceChangeListener>()

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        if (BuildConfig.DEBUG && Build.VERSION.SDK_INT < 21) {
            installMultiDex(context = base)
        }
    }

    override fun onCreate() {
        super.onCreate()

        // SafeWeb: before anything reads a preference. A data clear or a reinstall leaves this
        // install with no settings at all, and the copies kept outside the app folder are what
        // put them back. A preferences file written after it was opened is a file Android has
        // already cached, so this cannot wait for a background thread.
        com.safeweb.browser.policy.StateVault.restoreIfNeeded(this)

        // SafeWeb: first, so a crash after this point is written down rather than showing him a
        // dialog with nothing behind it.
        com.safeweb.browser.policy.CrashLog.install(this)

        // SafeWeb: apply the in-app language before any activity or string is resolved.
        val languageTag = getSharedPreferences("settings", 0).getString("appLanguage", "system")
        if (!languageTag.isNullOrEmpty() && languageTag != "system") {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(languageTag))
        } else {
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.getEmptyLocaleList())
        }
        if (Build.VERSION.SDK_INT >= 28) {
            if (getProcessName() == "$packageName:incognito") {
                WebView.setDataDirectorySuffix("incognito")
            }
        }

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            // SafeWeb: always, release included. A crash he can send is the only way to
            // see what happened on his phone.
            com.safeweb.browser.CrashLog.record(applicationContext, ex)

            if (defaultHandler != null) {
                defaultHandler.uncaughtException(thread, ex)
            } else {
                exitProcess(2)
            }
        }

        // SafeWeb: recorded, never rethrown. This handler used to rethrow in debug builds,
        // which is how a missing asset deep inside an Rx chain became "SafeWeb beta has
        // stopped" instead of a logged line. The crash file keeps the stack either way.
        RxJavaPlugins.setErrorHandler { throwable: Throwable? ->
            if (throwable != null) {
                com.safeweb.browser.CrashLog.record(applicationContext, throwable)
            }
        }

        // SafeWeb: load the four block tables off the main thread, so the first page load
        // does not wait on a 14 MB copy out of assets.
        Thread {
            com.safeweb.browser.policy.DomainPolicy.load(applicationContext)
        }.apply { isDaemon = true; name = "safeweb-policy" }.start()

        // SafeWeb: a service worker fetches outside the WebView client, so the same gate is
        // attached to that path too. Without it a page on an allowed site could register a
        // worker that fetches a blocked host and serves the answer back, from its cache as well.
        runCatching { com.safeweb.browser.policy.ServiceWorkerGate.install(this) }

        applicationComponent = DaggerAppComponent.builder()
                .application(this)
                .buildInfo(createBuildInfo())
                .build()
        injector.inject(this)

        // Follow the phone unless he has chosen otherwise. The old builds had no such choice:
        // "light" was the default, so a stored light value means he never picked, not that he
        // wants light. That is why the flag defaults to following the system, and why his
        // phone will come up dark after installing this.
        // The keys UserPreferences writes, so the theme has exactly one source of truth:
        // "theme_follow_system" and "Theme" (0 light, 1 dark, 2 black).
        val themePrefs = getSharedPreferences("settings", 0)
        val followsSystem = themePrefs.getBoolean("theme_follow_system", true)
        val storedTheme = themePrefs.getInt("Theme", 0)
        AppCompatDelegate.setDefaultNightMode(
                if (followsSystem) AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else if (storedTheme == 0) AppCompatDelegate.MODE_NIGHT_NO
                else AppCompatDelegate.MODE_NIGHT_YES
        )

        // SafeWeb: the copies are checked on every launch and rewritten when one was removed or
        // left stale, so a cleaning app deleting one of them is repaired on the next start.
        // Off the main thread: it reads the preferences files off the disk.
        Thread {
            com.safeweb.browser.policy.StateVault.verifyAndHeal(this)
        }.apply { isDaemon = true; name = "safeweb-vault" }.start()

        // SafeWeb: every preference change is a change to those copies, and so is leaving the
        // app. The listeners are held here on purpose: SharedPreferences keeps only a weak
        // reference, and a collected listener is a change that is never copied.
        for (name in VAULT_PREF_FILES) {
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                com.safeweb.browser.policy.StateVault.requestSave(applicationContext)
            }
            getSharedPreferences(name, 0).registerOnSharedPreferenceChangeListener(listener)
            vaultListeners.add(listener)
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: android.os.Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                com.safeweb.browser.policy.StateVault.flush(applicationContext)
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: android.os.Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        // SafeWeb: no first-run seeding. Upstream copied a set of default bookmarks into the
        // database the first time the app started; a single-purpose browser starts empty.
        if (buildInfo.buildType == BuildType.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        registerActivityLifecycleCallbacks(object : MemoryLeakUtils.LifecycleAdapter() {
            override fun onActivityDestroyed(activity: Activity) {
                logger.log(TAG, "Cleaning up after the Android framework")
                MemoryLeakUtils.clearNextServedView(activity, this@BrowserApp)
            }
        })

        DynamicColors.applyToActivitiesIfAvailable(this)
    }

    /**
     * Create the [BuildType] from the [BuildConfig].
     */
    private fun createBuildInfo() = BuildInfo(when {
        BuildConfig.DEBUG -> BuildType.DEBUG
        else -> BuildType.RELEASE
    })

    companion object {
        private const val TAG = "BrowserApp"

        /** Every preferences file the app writes a setting into. */
        private val VAULT_PREF_FILES = listOf(
            "settings",
            "com.cookiegames.smartcookie",
            "ad_block_settings",
            "developer_settings",
            "safeweb_downloads",
            "safeweb-recent",
            "myPref",
        )

        init {
            AppCompatDelegate.setCompatVectorFromResourcesEnabled(Build.VERSION.SDK_INT == Build.VERSION_CODES.KITKAT)
        }
    }

}