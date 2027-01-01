/*
 * Copyright 2014 A.C.R. Development
 */

package com.cookiegames.smartcookie.view

import com.safeweb.browser.desktop.DesktopMode
import com.safeweb.browser.policy.WebDarkMode
import com.safeweb.browser.tabs.TabFreeze
import org.json.JSONObject
import org.json.JSONTokener
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.*
import android.net.http.SslCertificate
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Message
import android.os.SystemClock
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintJob
import android.print.PrintManager
import android.view.*
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.View.OnTouchListener
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebSettings.LayoutAlgorithm
import android.webkit.WebView
import android.widget.Toast
import androidx.collection.ArrayMap
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.cookiegames.smartcookie.DeviceCapabilities
import com.cookiegames.smartcookie.controller.UIController
import com.cookiegames.smartcookie.di.DatabaseScheduler
import com.cookiegames.smartcookie.di.MainScheduler
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.dialog.LightningDialogBuilder
import com.cookiegames.smartcookie.download.LightningDownloadListener
import com.cookiegames.smartcookie.isSupported
import com.cookiegames.smartcookie.log.Logger
import com.cookiegames.smartcookie.network.NetworkConnectivityModel
import com.cookiegames.smartcookie.preference.UserPreferences
import com.cookiegames.smartcookie.preference.userAgent
import com.cookiegames.smartcookie.ssl.SslState
import com.cookiegames.smartcookie.utils.*
import com.cookiegames.smartcookie.view.find.FindResults
import io.reactivex.Observable
import io.reactivex.Scheduler
import io.reactivex.Single
import io.reactivex.disposables.Disposable
import java.lang.ref.WeakReference
import javax.inject.Inject

/**
 * [SmartCookieView] acts as a tab for the browser, handling WebView creation and handling logic, as
 * well as properly initialing it. All interactions with the WebView should be made through this
 * class.
 */

class SmartCookieView(
        private val activity: Activity,
        tabInitializer: TabInitializer,
        val isIncognito: Boolean,
        private val homePageInitializer: HomePageInitializer,
        private val incognitoPageInitializer: IncognitoPageInitializer,
        private val bookmarkPageInitializer: BookmarkPageInitializer,
        private val downloadPageInitializer: DownloadPageInitializer,
        private val historyPageInitializer: HistoryPageInitializer,
        private val logger: Logger
) {

    /**
     * The unique ID of the view.
     */
    val id = View.generateViewId()

    /**
     * Getter for the [SmartCookieViewTitle] of the current LightningView instance.
     *
     * @return a NonNull instance of LightningViewTitle
     */
    val titleInfo: SmartCookieViewTitle

    /**
     * Gets the current WebView instance of the tab.
     *
     * @return the WebView instance of the tab, which can be null.
     */
    var webView: WebView? = null
        private set

    private val uiController: UIController
    private val gestureDetector: GestureDetector
    private val paint = Paint()

    /**
     * Sets whether this tab was the result of a new intent sent to the browser.
     */
    var isNewTab: Boolean = false

    /**
     * When this tab was last on screen (elapsed realtime). Background freezing measures
     * inactivity from here; switching away and finishing a load both move it.
     */
    var lastActiveAtMs: Long = SystemClock.elapsedRealtime()

    /**
     * True when this tab's WebView has been discarded to free its memory. The tab itself,
     * its title, favicon and the snapshot below stay, so the tab list reads the same and
     * coming back to the tab rebuilds the page where it was left. See [freezeIfEligible].
     */
    var isFrozen: Boolean = false
        private set

    private var frozenState: Bundle? = null
    private var frozenUrl: String? = null
    private var frozenScrollX: Int = 0
    private var frozenScrollY: Int = 0
    private var frozenFormJson: String? = null
    private var pendingRestore: Boolean = false

    /**
     * This method sets the tab as the foreground tab or the background tab.
     */
    var isForegroundTab: Boolean = false
        set(isForeground) {
            field = isForeground
            uiController.tabChanged(this)
        }
    /**
     * Gets whether or not the page rendering is inverted or not. The main purpose of this is to
     * indicate that JavaScript should be run at the end of a page load to invert only the images
     * back to their non-inverted states.
     *
     * @return true if the page is in inverted mode, false otherwise.
     */
    var invertPage = false
        private set
    /**
     * True when the page on screen is in desktop mode. Read from the per-site choice rather than
     * kept as a flag of its own, so the wide-viewport script and the menu item cannot disagree
     * about which mode the page is in.
     */
    val toggleDesktop: Boolean
        get() = DesktopMode.isOn(
            activity, DesktopMode.siteKeyOf(webView?.url), userPreferences.desktopModeDefault
        )
    private val webViewHandler = WebViewHandler(this)

    /**
     * This method gets the additional headers that should be added with each request the browser
     * makes.
     *
     * @return a non null Map of Strings with the additional request headers.
     */
    internal val requestHeaders = ArrayMap<String, String>()

    private val maxFling: Float

    @Inject internal lateinit var userPreferences: UserPreferences
    @Inject internal lateinit var dialogBuilder: LightningDialogBuilder
    @Inject internal lateinit var proxyUtils: ProxyUtils
    @Inject @field:DatabaseScheduler internal lateinit var databaseScheduler: Scheduler
    @Inject @field:MainScheduler internal lateinit var mainScheduler: Scheduler
    @Inject lateinit var networkConnectivityModel: NetworkConnectivityModel

    private val smartCookieWebClient: SmartCookieWebClient

    /** The document-start fingerprint guard, when this WebView supports installing one. */
    private var fingerprintHandler: androidx.webkit.ScriptHandler? = null

    /** True when document-start scripts are unavailable and page-start injection is used. */
    private var fingerprintFallback = false

    private val networkDisposable: Disposable

    /**
     * This method determines whether the current tab is visible or not.
     *
     * @return true if the WebView is non-null and visible, false otherwise.
     */
    val isShown: Boolean
        get() = webView?.isShown == true

    /**
     * Gets the current progress of the WebView.
     *
     * @return returns a number between 0 and 100 with the current progress of the WebView. If the
     * WebView is null, then the progress returned will be 100.
     */
    val progress: Int
        get() = webView?.progress ?: 100

    /**
     * Get the current user agent used by the WebView.
     *
     * @return retuns the current user agent of the WebView instance, or an empty string if the
     * WebView is null.
     */
    private val userAgent: String
        get() = webView?.settings?.userAgentString ?: ""

    /**
     * Gets the favicon currently in use by the page. If the current page does not have a favicon,
     * it returns a default icon.
     *
     * @return a non-null Bitmap with the current favicon.
     */
    val favicon: Bitmap?
        get() = titleInfo.getFavicon()

    /**
     * Get the current title of the page, retrieved from the title object.
     *
     * @return the title of the page, or an empty string if there is no title.
     */
    val title: String
        get() = titleInfo.getTitle() ?: ""

    /**
     * Get the current [SslCertificate] if there is any associated with the current page.
     */
    val sslCertificate: SslCertificate?
        get() = webView?.certificate

    /**
     * Get the current URL of the WebView, or an empty string if the WebView is null or the URL is
     * null.
     *
     * @return the current URL or an empty string.
     */
    val url: String
        get() = webView?.url ?: frozenUrl ?: ""

    init {
        activity.injector.inject(this)
        uiController = activity as UIController

        titleInfo = SmartCookieViewTitle(activity)

        maxFling = ViewConfiguration.get(activity).scaledMaximumFlingVelocity.toFloat()
        smartCookieWebClient = SmartCookieWebClient(activity, this)
        gestureDetector = GestureDetector(activity, CustomGestureListener())
    }

    /**
     * Builds this tab's WebView with its clients, settings and preferences. Used for the
     * first page and again when a frozen tab is thawed, so a restored tab is wired exactly
     * like a new one: same policy client, same download listener, same dark mode.
     */
    private fun createWebView(): WebView {
        val tab = WebView(activity).also { webView = it }.apply {
            id = this@SmartCookieView.id

            isFocusableInTouchMode = true
            isFocusable = true
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                isAnimationCacheEnabled = false
                isAlwaysDrawnWithCacheEnabled = false
            }
            setBackgroundColor(Color.WHITE)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // A private tab neither offers saved data to a page nor lets an autofill
                // service learn what was typed into it.
                importantForAutofill = if (isIncognito) {
                    View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
                } else {
                    View.IMPORTANT_FOR_AUTOFILL_YES
                }
            }

            isScrollbarFadingEnabled = true
            isSaveEnabled = true
            setNetworkAvailable(true)
            webChromeClient = SmartCookieChromeClient(activity, this@SmartCookieView)
            webViewClient = smartCookieWebClient

            setDownloadListener(LightningDownloadListener(activity, isIncognito))
            setOnTouchListener(TouchListener())
            initializeSettings()
        }
        initializePreferences()
        WebDarkMode.apply(tab, userPreferences.darkModeExtension)
        return tab
    }

    init {
        // The first WebView, built the same way a thawed tab rebuilds its own.
        val tab = createWebView()


        tabInitializer.initialize(tab, requestHeaders)

        networkDisposable = networkConnectivityModel.connectivity()
            .observeOn(mainScheduler)
            .subscribe(::setNetworkAvailable)

        // Dark on web content is applied in createWebView, so a thawed tab gets it too.
        // One warm connection, for the last site he was on: the cheapest of the speed techniques
        // and the only one that costs nothing when it is wrong. It needs a WebView, which is why
        // it lives here and not on the start page, and it is a no-op on a metered connection or a
        // host the policy closes.
        // Never in a private tab: warming the last normal site would announce it from
        // the private session and tie the two together on the network. Off by default,
        // and never while data saver is in force: a handshake nobody asked for is still
        // his data.
        runCatching {
            if (!isIncognito && userPreferences.preconnectEnabled &&
                !com.safeweb.browser.speed.Speculation.dataSaverActive(activity, userPreferences)
            ) {
                com.safeweb.browser.policy.Speculative.warmLastSite(webView!!, activity)
            }
        }
        // The cache has a ceiling; checked once per process, off the UI thread.
        if (!isIncognito) {
            runCatching {
                com.safeweb.browser.speed.WebCacheManager.maybeTrim(webView!!, activity)
            }
            }
        }
    }

    fun setWhitelistIntent(a: Boolean) {
        smartCookieWebClient.setWhitelist(a)
    }

    fun currentSslState(): SslState = smartCookieWebClient.sslState

    fun sslStateObservable(): Observable<SslState> = smartCookieWebClient.sslStateObservable()

    /**
     * This method loads the homepage for the browser. Either it loads the URL stored as the
     * homepage, or loads the startpage or bookmark page if either of those are set as the homepage.
     */
    fun loadHomePage() {
        if(isIncognito){
            reinitialize(incognitoPageInitializer)
        }
        else{
            reinitialize(homePageInitializer)
        }
    }

    private fun reinitialize(tabInitializer: TabInitializer) {
        webView?.let { tabInitializer.initialize(it, requestHeaders) }
    }

    /**
     * This function loads the bookmark page via the [BookmarkPageInitializer].
     */
    fun loadBookmarkPage() {
        reinitialize(bookmarkPageInitializer)
    }

    /**
     * This function loads the download page via the [DownloadPageInitializer].
     */
    fun loadDownloadsPage() {
        reinitialize(downloadPageInitializer)
    }

    /**
     * This function loads the history page via the [HistoryPageInitializer].
     */
    fun loadHistoryPage() {
        reinitialize(historyPageInitializer)
    }

    /**
     * The speed choices, applied to this tab: cache mode for the connection as it is
     * now, pictures deferred while data saver is in force, the Save-Data header sites
     * can honour, and the badge in the address bar that says data saver is on. Called
     * when preferences change, when the network changes, and before a load the app
     * starts itself, so "auto on mobile data" follows the connection instead of the
     * moment the tab was opened.
     */
    /**
     * When his finger last landed on this tab, recorded by the WebView's own touch
     * listener. A page script can dispatch synthetic touch events, but those never reach
     * the View's touch pipeline, so this is the one signal a page cannot fake. It gates
     * what a page may ask the app for that would spend his data: [allowImagesFromPage].
     */
    @Volatile
    var lastUserTouchAt: Long = 0L
        private set

    /**
     * A page asked to lift the deferred-image block because he tapped a picture. Honoured
     * only right after a real touch: without that, any page could call the bridge from its
     * own script and load every image it deferred, which is the data he turned saver on to
     * save. A no-op when nothing is deferred, and never when he blocked images himself.
     */
    fun allowImagesFromPage(): Boolean {
        val settings = webView?.settings ?: return false
        if (!settings.blockNetworkImage) return true
        if (userPreferences.blockImagesEnabled) return false
        val touchedAt = lastUserTouchAt
        if (touchedAt == 0L) return false
        if (System.currentTimeMillis() - touchedAt > TOUCH_WINDOW_MS) return false
        settings.blockNetworkImage = false
        return true
    }

    fun applySpeedSettings() {
        val settings = webView?.settings ?: return
        val network = com.safeweb.browser.speed.NetworkState.kind(activity)
        val dataSaver = com.safeweb.browser.speed.SpeedPolicy.dataSaverActive(
            mode = userPreferences.dataSaverMode,
            network = network,
            systemRestricted = com.safeweb.browser.speed.NetworkState.systemRestricted(activity),
            legacySaveDataHeader = userPreferences.saveDataEnabled,
        )
        settings.cacheMode =
            com.safeweb.browser.speed.SpeedPolicy.cacheMode(isIncognito, network)
        settings.blockNetworkImage = userPreferences.blockImagesEnabled || dataSaver
        // Autoplay stays off in every mode, data saver or not.
        settings.mediaPlaybackRequiresUserGesture = true
        if (dataSaver) {
            requestHeaders[HEADER_SAVEDATA] = "on"
        } else {
            requestHeaders.remove(HEADER_SAVEDATA)
        }
        smartCookieWebClient.dataSaverActive = dataSaver
        runCatching {
            val badge = activity.findViewById<android.widget.TextView>(
                com.cookiegames.smartcookie.R.id.search_data_saver
            )
            badge?.visibility = if (dataSaver) View.VISIBLE else View.GONE
        }
    }

    /**
     * Initialize the preference driven settings of the WebView. This method must be called whenever
     * the preferences are changed within SharedPreferences.
     */
    @SuppressLint("NewApi", "SetJavaScriptEnabled")
    fun initializePreferences() {
        val settings = webView?.settings ?: return

        smartCookieWebClient.updatePreferences()

        val modifiesHeaders = userPreferences.doNotTrackEnabled
            || userPreferences.saveDataEnabled
            || userPreferences.removeIdentifyingHeadersEnabled

        if (userPreferences.doNotTrackEnabled) {
            requestHeaders[HEADER_DNT] = "1"
        } else {
            requestHeaders.remove(HEADER_DNT)
        }

        applySpeedSettings()

        if (userPreferences.removeIdentifyingHeadersEnabled) {
            requestHeaders[HEADER_REQUESTED_WITH] = ""
            requestHeaders[HEADER_WAP_PROFILE] = ""
        } else {
            requestHeaders.remove(HEADER_REQUESTED_WITH)
            requestHeaders.remove(HEADER_WAP_PROFILE)
        }

        // Pinned: the row is gone, and a stored value from an older install must not win.
        settings.defaultTextEncodingName = "UTF-8"
        setColorMode(com.cookiegames.smartcookie.view.RenderingMode.NORMAL)

        if (!isIncognito) {
            settings.setGeolocationEnabled(userPreferences.locationEnabled)
        } else {
            settings.setGeolocationEnabled(false)
        }

        setUserAgentForPreference(userPreferences)

        settings.saveFormData = userPreferences.savePasswordsEnabled && !isIncognito

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.mixedContentMode = if (isIncognito || userPreferences.blockMixedContentEnabled) {
                WebSettings.MIXED_CONTENT_NEVER_ALLOW
            } else {
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
        }

        // Pinned on. The inspector, the notice card and the content scorer all run through
        // page script, so a stored "off" from an older install would silently disable them.
        if (true) {
            settings.javaScriptEnabled = true
            // SafeWeb: a page must never open a window on its own. A window.open()
            // without a tap on the page is dropped outright.
            settings.javaScriptCanOpenWindowsAutomatically = false
        } else {
            settings.javaScriptEnabled = false
            settings.javaScriptCanOpenWindowsAutomatically = false
        }

        if (userPreferences.textReflowEnabled) {
            settings.layoutAlgorithm = LayoutAlgorithm.NARROW_COLUMNS
            try {
                settings.layoutAlgorithm = LayoutAlgorithm.TEXT_AUTOSIZING
            } catch (e: Exception) {
                // This shouldn't be necessary, but there are a number
                // of KitKat devices that crash trying to set this
                logger.log(TAG, "Problem setting LayoutAlgorithm to TEXT_AUTOSIZING")
            }
        } else {
            settings.layoutAlgorithm = LayoutAlgorithm.NORMAL
        }

        // blockNetworkImage is set in applySpeedSettings: the user's own block-images
        // choice, or data saver deferring pictures behind a tap.

        // SafeWeb: a page that asks for a window gets one, as a tab. With this off the WebView
        // never asks at all and window.open returns null, so a sign-in page that opens its form
        // in a popup tapped into nothing: "Continue with email" on Pinterest did exactly that.
        // The chrome client turns each request into a tab, and that tab is an ordinary tab, so
        // the same policy decides what may load in it.
        settings.setSupportMultipleWindows(true)

        settings.useWideViewPort = userPreferences.useWideViewPortEnabled
        settings.loadWithOverviewMode = userPreferences.overviewModeEnabled
        settings.textZoom = when (userPreferences.textSize) {
            0 -> 200
            1 -> 150
            2 -> 125
            3 -> 100
            4 -> 75
            5 -> 50
            6 -> 25
            7 -> 20
            else -> throw IllegalArgumentException("Unsupported text size")
        }

        applyThirdPartyCookiePolicy(webView?.url)
        applyFingerprintProtection()
    }

    /**
     * Third-party cookies for this tab, decided by the top-level site: refused while
     * blocking is on, except on a site he excepted in Privacy settings. Called when
     * preferences are applied and again at every page start, because the platform call
     * is per-WebView and the top site is what changes. Applies in private tabs exactly
     * as in normal ones; the exception list is the only part that is shared, and it is
     * his own list, visible in settings.
     */
    fun applyThirdPartyCookiePolicy(topUrl: String?) {
        val view = webView ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return
        val topHost = runCatching {
            topUrl?.let { android.net.Uri.parse(it).host }
        }.getOrNull()
        val accept = com.safeweb.browser.privacy.PrivacyRules.acceptThirdPartyCookies(
            blockEnabled = userPreferences.blockThirdPartyCookiesEnabled,
            topHost = topHost,
            exceptions = com.safeweb.browser.privacy.PrivacyRules.parseExceptions(
                userPreferences.thirdPartyCookieExceptions
            ),
        )
        runCatching {
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, accept)
        }
    }

    /**
     * Installs or removes the fingerprint guard to match the setting. Installed once
     * per tab as a document-start script where supported; where it is not, the web
     * client evaluates the same script at page start (see [injectFingerprintFallback]).
     * A page already loaded keeps the guard it started with until it reloads — injected
     * prototype wraps cannot be unwrapped from outside, and pretending otherwise would
     * be the dishonest version of this switch.
     */
    private fun applyFingerprintProtection() {
        val view = webView ?: return
        if (userPreferences.fingerprintProtectionEnabled) {
            if (fingerprintHandler == null && !fingerprintFallback) {
                fingerprintHandler =
                    com.safeweb.browser.privacy.FingerprintGuard.install(view)
                fingerprintFallback = fingerprintHandler == null
            }
        } else {
            runCatching { fingerprintHandler?.remove() }
            fingerprintHandler = null
            fingerprintFallback = false
        }
    }

    /** Page-start injection for WebViews without document-start scripts. */
    fun injectFingerprintFallback() {
        if (!fingerprintFallback) return
        if (!userPreferences.fingerprintProtectionEnabled) return
        val view = webView ?: return
        runCatching {
            view.evaluateJavascript(
                com.safeweb.browser.privacy.FingerprintGuard.script(), null
            )
        }
    }
    
    @SuppressLint("NewApi")
    private fun WebView.initializeSettings() {
        settings.apply {
            mediaPlaybackRequiresUserGesture = true

            if (API >= Build.VERSION_CODES.LOLLIPOP) {
                // An https page must not pull http parts in behind the padlock. Blocked by
                // default and always in incognito; turning the switch off only relaxes to
                // the platform compatibility mode, never to allow-all.
                mixedContentMode = if (isIncognito || userPreferences.blockMixedContentEnabled) {
                    WebSettings.MIXED_CONTENT_NEVER_ALLOW
                } else {
                    WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                }
            }

            if (!isIncognito || DeviceCapabilities.FULL_INCOGNITO.isSupported) {
                domStorageEnabled = true
                databaseEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
            } else {
                domStorageEnabled = false
                databaseEnabled = false
                cacheMode = WebSettings.LOAD_NO_CACHE
            }

            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            allowContentAccess = true
            allowFileAccess = true
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                getPathObservable("geolocation")
                    .subscribeOn(databaseScheduler)
                    .observeOn(mainScheduler)
                    .subscribe { file ->
                        setGeolocationDatabasePath(file.path)
                    }
            }
        }

    }

    private fun getPathObservable(subFolder: String) = Single.fromCallable {
        activity.getDir(subFolder, 0)
    }

    /**
     * Flips this site's desktop choice, applies it to the tab and reloads the page in place.
     *
     * In place, because the page he is looking at is the page he asked to see as a desktop page;
     * a new tab would leave the old one behind and lose where he was. Returns the new state, so
     * the menu can say what the site is now.
     */
    fun toggleDesktopMode(): Boolean {
        val url = webView?.url ?: return false
        val key = DesktopMode.siteKeyOf(url) ?: return false
        val on = !DesktopMode.isOn(activity, key, userPreferences.desktopModeDefault)
        DesktopMode.set(activity, key, on)
        applyUserAgent(url)
        webView?.reload()
        return on
    }

    /**
     * Sets the user agent the next request from this tab carries for [url]: a desktop one when
     * the site is in desktop mode, and the user's own choice of phone user agent otherwise.
     *
     * The `; wv` token is dropped from the phone agent here as well as at page start, because a
     * site that sees it knows it is being read inside an app and some of them refuse to sign
     * anyone in.
     */
    fun applyUserAgent(url: String?) {
        val view = webView ?: return
        val desktop = DesktopMode.isOn(
            activity, DesktopMode.siteKeyOf(url), userPreferences.desktopModeDefault
        )
        view.settings.userAgentString = if (desktop) {
            DesktopMode.desktopUserAgent(activity)
        } else {
            userPreferences.userAgent(activity.application).replace("; wv", "")
        }
    }

    /**
     * This method sets the user agent of the current tab: the site's own desktop choice when it
     * has one, and the user's preference otherwise.
     */
    private fun setUserAgentForPreference(userPreferences: UserPreferences) {
        applyUserAgent(webView?.url)
    }

    /**
     * Save the state of the tab and return it as a [Bundle].
     */
    fun saveState(): Bundle =
        frozenState?.let { Bundle(it) }
            ?: Bundle(ClassLoader.getSystemClassLoader()).also {
                webView?.saveState(it)
            }

    /** True while the page is still loading, so freezing waits for it to settle. */
    val isLoading: Boolean
        get() = webView != null && progress in 1..99

    private fun freezeState(
        hasPlayingMedia: Boolean,
        hasUnsavedFormInput: Boolean,
        hasActiveDownload: Boolean
    ) = TabFreeze.TabState(
        isForeground = isForegroundTab,
        isAlreadyFrozen = isFrozen,
        lastActiveAtMs = lastActiveAtMs,
        isLoading = isLoading,
        hasPlayingMedia = hasPlayingMedia,
        hasUnsavedFormInput = hasUnsavedFormInput,
        hasActiveDownload = hasActiveDownload,
        isInternalPage = url.isSpecialUrl(),
        url = url
    )

    /**
     * Discards this tab's WebView if [TabFreeze] allows it, keeping a snapshot to restore
     * from: the state bundle (history), URL, title and favicon (kept in [titleInfo]),
     * scroll position and form values.
     *
     * The page itself is asked first, because only it knows whether media is playing or a
     * form holds unsent typing. Either one keeps the tab alive, whatever the timeout or
     * the memory pressure says. [onDone] reports whether the tab actually froze.
     */
    fun freezeIfEligible(
        enabled: Boolean,
        timeoutMinutes: Int,
        memoryPressure: Boolean,
        hasActiveDownload: Boolean,
        onDone: (Boolean) -> Unit = {}
    ) {
        val view = webView
        if (view == null || isFrozen) {
            onDone(false)
            return
        }
        // The cheap checks first, so a foreground or too-recent tab is never even probed.
        if (!TabFreeze.shouldFreeze(
                freezeState(false, false, hasActiveDownload),
                SystemClock.elapsedRealtime(), enabled, timeoutMinutes, memoryPressure
            )
        ) {
            onDone(false)
            return
        }
        view.evaluateJavascript(FREEZE_PROBE_JS) { raw ->
            // The tab may have been brought forward, navigated or destroyed while the
            // probe was in flight; freezing then would discard the wrong page.
            if (webView !== view || isForegroundTab || isFrozen) {
                onDone(false)
                return@evaluateJavascript
            }
            val probe = runCatching {
                JSONObject(JSONTokener(raw ?: "null").nextValue() as String)
            }.getOrNull()
            if (probe == null) {
                // No answer from the page means its state is unknown, and unknown is
                // treated as busy rather than frozen on a guess.
                onDone(false)
                return@evaluateJavascript
            }
            if (!TabFreeze.shouldFreeze(
                    freezeState(
                        hasPlayingMedia = probe.optBoolean("media"),
                        hasUnsavedFormInput = probe.optBoolean("dirty"),
                        hasActiveDownload = hasActiveDownload
                    ),
                    SystemClock.elapsedRealtime(), enabled, timeoutMinutes, memoryPressure
                )
            ) {
                onDone(false)
                return@evaluateJavascript
            }

            frozenState = Bundle(ClassLoader.getSystemClassLoader()).also { view.saveState(it) }
            frozenUrl = view.url ?: url
            frozenScrollX = probe.optInt("scrollX", view.scrollX)
            frozenScrollY = probe.optInt("scrollY", view.scrollY)
            frozenFormJson = probe.optJSONArray("fields")?.toString()
            isFrozen = true
            logger.log(TAG, "Freezing background tab: $frozenUrl")
            destroyWebViewOnly(view)
            onDone(true)
        }
    }

    /** Tears the WebView down without ending the tab: freezing's half of [onDestroy]. */
    private fun destroyWebViewOnly(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        view.stopLoading()
        view.onPause()
        view.visibility = View.GONE
        view.removeAllViews()
        view.destroyDrawingCache()
        view.destroy()
        if (webView === view) webView = null
    }

    /**
     * Rebuilds a frozen tab's WebView and restores the snapshot: history first, scroll and
     * form values once the page finishes (see [onPageFinishedRestore]). The restore goes
     * through the same navigation refusal as any load, so a site that was blocked while
     * the tab sat frozen stays blocked. Returns true when the tab was frozen.
     */
    fun thawIfFrozen(): Boolean {
        if (!isFrozen) return false
        val url = frozenUrl.orEmpty()
        val state = frozenState
        isFrozen = false
        frozenState = null
        pendingRestore = true
        lastActiveAtMs = SystemClock.elapsedRealtime()
        val view = createWebView()
        logger.log(TAG, "Thawing frozen tab: $url")
        val restore = {
            val restored = state?.let { runCatching { view.restoreState(it) }.getOrNull() }
            if (restored == null && url.isNotBlank()) {
                applyUserAgent(url)
                view.loadUrl(url, requestHeaders)
            }
        }
        if (url.isBlank() || !refuseNavigation(url, restore)) {
            restore()
        } else {
            // The gate refused this page while the tab sat frozen, so nothing is restored:
            // the tab keeps showing the block page the refusal put there, with no pending
            // restore left to fire on whatever loads next, and no snapshot kept.
            pendingRestore = false
            frozenScrollX = 0
            frozenScrollY = 0
            frozenFormJson = null
        }
        return true
    }

    /**
     * Called by the web client when a page finishes. The first real page after a thaw gets
     * its scroll position and form values back, then the snapshot is dropped.
     */
    fun onPageFinishedRestore(finishedUrl: String) {
        if (!pendingRestore || finishedUrl == "about:blank") return
        pendingRestore = false
        lastActiveAtMs = SystemClock.elapsedRealtime()
        val view = webView ?: return
        val x = frozenScrollX
        val y = frozenScrollY
        val form = frozenFormJson
        frozenUrl = null
        frozenFormJson = null
        view.postDelayed({
            if (webView === view) {
                view.evaluateJavascript(
                    "window.scrollTo($x, $y);" +
                        (form?.let { restoreFormJs(it) } ?: ""),
                    null
                )
            }
        }, 150)
    }

    private fun restoreFormJs(fieldsJson: String): String = """
        (function() {
          var fields = $fieldsJson;
          var els = document.querySelectorAll('input,textarea,select');
          fields.forEach(function(f) {
            var el = null;
            if (f.k && f.k.charAt(0) === '#') el = els[parseInt(f.k.slice(1), 10)];
            if (!el && f.k) el = document.getElementById(f.k);
            if (!el && f.k) el = document.querySelector('[name="' + f.k.replace(/"/g, '') + '"]');
            if (!el) return;
            if (f.t === 'checkbox' || f.t === 'radio') el.checked = (f.v === '1');
            else el.value = f.v;
          });
        })();
    """.trimIndent()

    /**
     * Pause the current WebView instance.
     */
    fun onPause() {
        webView?.onPause()
        logger.log(TAG, "WebView onPause: " + webView?.id)
    }

    /**
     * Resume the current WebView instance.
     */
    fun onResume() {
        webView?.onResume()
        logger.log(TAG, "WebView onResume: " + webView?.id)
    }

    /**
     * Notify the WebView to stop the current load.
     */
    fun stopLoading() {
        webView?.stopLoading()
    }

    /**
     * This method forces the layer type to hardware, which
     * enables hardware rendering on the WebView instance
     * of the current LightningView.
     */
    private fun setHardwareRendering() {
        webView?.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
    }

    /**
     * This method sets the layer type to none, which
     * means that either the GPU and CPU can both compose
     * the layers when necessary.
     */
    private fun setNormalRendering() {
        webView?.setLayerType(View.LAYER_TYPE_NONE, null)
    }

    /**
     * This method forces the layer type to software, which
     * disables hardware rendering on the WebView instance
     * of the current LightningView and makes the CPU render
     * the view.
     */
    fun setSoftwareRendering() {
        webView?.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    /**
     * Sets the current rendering color of the WebView instance
     * of the current LightningView. The for modes are normal
     * rendering, inverted rendering, grayscale rendering,
     * and inverted grayscale rendering
     *
     * @param mode the integer mode to set as the rendering mode.
     * see the numbers in documentation above for the
     * values this method accepts.
     */
    private fun setColorMode(mode: RenderingMode) {
        invertPage = false
        when (mode) {
            RenderingMode.NORMAL -> {
                paint.colorFilter = null
                // setSoftwareRendering(); // Some devices get segfaults
                // in the WebView with Hardware Acceleration enabled,
                // the only fix is to disable hardware rendering
                setNormalRendering()
                invertPage = false
            }
            RenderingMode.INVERTED -> {
                val filterInvert = ColorMatrixColorFilter(
                        negativeColorArray)
                paint.colorFilter = filterInvert
                setHardwareRendering()

                invertPage = true
            }
            RenderingMode.GRAYSCALE -> {
                val cm = ColorMatrix()
                cm.setSaturation(0f)
                val filterGray = ColorMatrixColorFilter(cm)
                paint.colorFilter = filterGray
                setHardwareRendering()
            }
            RenderingMode.INVERTED_GRAYSCALE -> {
                val matrix = ColorMatrix()
                matrix.set(negativeColorArray)
                val matrixGray = ColorMatrix()
                matrixGray.setSaturation(0f)
                val concat = ColorMatrix()
                concat.setConcat(matrix, matrixGray)
                val filterInvertGray = ColorMatrixColorFilter(concat)
                paint.colorFilter = filterInvertGray
                setHardwareRendering()

                invertPage = true
            }

            RenderingMode.INCREASE_CONTRAST -> {
                val increaseHighContrast = ColorMatrixColorFilter(increaseContrastColorArray)
                paint.colorFilter = increaseHighContrast
                setHardwareRendering()
            }
        }

    }

    /**
     * Pauses the JavaScript timers of the
     * WebView instance, which will trigger a
     * pause for all WebViews in the app.
     */
    fun pauseTimers() {
        webView?.pauseTimers()
        logger.log(TAG, "Pausing JS timers")
    }

    /**
     * Resumes the JavaScript timers of the
     * WebView instance, which will trigger a
     * resume for all WebViews in the app.
     */
    fun resumeTimers() {
        webView?.resumeTimers()
        logger.log(TAG, "Resuming JS timers")
    }

    /**
     * Requests focus down on the WebView instance
     * if the view does not already have focus.
     */
    fun requestFocus() {
        if (webView?.hasFocus() == false) {
            webView?.requestFocus()
        }
    }

    /**
     * Sets the visibility of the WebView to either
     * View.GONE, View.VISIBLE, or View.INVISIBLE.
     * other values passed in will have no effect.
     *
     * @param visible the visibility to set on the WebView.
     */
    fun setVisibility(visible: Int) {
        webView?.visibility = visible
    }

    /**
     * Tells the WebView to reload the current page.
     * If the proxy settings are not ready then the
     * this method will not have an affect as the
     * proxy must start before the load occurs.
     */
    fun reload() {
        if (thawIfFrozen()) return
        // Check if configured proxy is available
        if (!proxyUtils.isProxyReady(activity)) {
            // User has been notified
            return
        }
        //webView?.reload()
        smartCookieWebClient.reloadIncludingErrorPage(webView)
    }

    /**
     * Finds all the instances of the text passed to this
     * method and highlights the instances of that text
     * in the WebView.
     *
     * @param text the text to search for.
     */
    @SuppressLint("NewApi")
    fun find(text: String): FindResults {
        webView?.findAllAsync(text)

        return object : FindResults {
            override fun nextResult() {
                webView?.findNext(true)
            }

            override fun previousResult() {
                webView?.findNext(false)
            }

            override fun clearResults() {
                webView?.clearMatches()
            }
        }
    }

    /**
     * Notify the tab to shutdown and destroy
     * its WebView instance and to remove the reference
     * to it. After this method is called, the current
     * instance of the LightningView is useless as
     * the WebView cannot be recreated using the public
     * api.
     */
    // TODO fix bug where WebView.destroy is being called before the tab
    // is removed and would cause a memory leak if the parent check
    // was not in place.
    fun onDestroy() {
        isFrozen = false
        frozenState = null
        frozenUrl = null
        frozenFormJson = null
        pendingRestore = false
        networkDisposable.dispose()
        webView?.let { tab ->
            // Check to make sure the WebView has been removed
            // before calling destroy() so that a memory leak is not created
            val parent = tab.parent as? ViewGroup
            if (parent != null) {
                logger.log(TAG, "WebView was not detached from window before onDestroy")
                parent.removeView(webView)
            }
            tab.stopLoading()
            tab.onPause()
            tab.clearHistory()
            if (isIncognito) {
                // This tab's own traces go with it even when other private tabs keep
                // the session (and its shared stores) alive.
                runCatching { tab.clearFormData() }
            }
            runCatching { fingerprintHandler?.remove() }
            fingerprintHandler = null
            tab.visibility = View.GONE
            tab.removeAllViews()
            tab.destroyDrawingCache()
            tab.destroy()

            webView = null
        }
    }

    /**
     * Tell the WebView to navigate backwards
     * in its history to the previous page.
     */
    fun goBack() {
        if(url.contains("about:blank")){
            webView?.goBack()
            webView?.goBack()
        }
        else{
            webView?.goBack()
        }
    }

    /**
     * Tell the WebView to navigate forwards
     * in its history to the next page.
     */
    fun goForward() {
        webView?.goForward()
    }

    /**
     * Notifies the [WebView] whether the network is available or not.
     */
    private fun setNetworkAvailable(isAvailable: Boolean) {
        webView?.setNetworkAvailable(isAvailable)
        // Wi-Fi to mobile data (or back) is exactly when auto data saver and the
        // offline cache mode have to change their answer.
        runCatching { applySpeedSettings() }
    }

    fun createWebPagePrint(webView: WebView) {
        /*if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT)
            return;*/
        val printManager: PrintManager = activity.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val printAdapter: PrintDocumentAdapter = webView.createPrintDocumentAdapter()
        val jobName: String = " Document"
        val builder: PrintAttributes.Builder = PrintAttributes.Builder()
        builder.setMediaSize(PrintAttributes.MediaSize.ISO_A5)
        val printJob: PrintJob = printManager.print(jobName, printAdapter, builder.build())
        if (printJob.isCompleted()) {
            Toast.makeText(activity, android.R.string.yes, Toast.LENGTH_LONG).show()
        } else if (printJob.isFailed()) {
            Toast.makeText(activity, android.R.string.no, Toast.LENGTH_LONG).show()
        }
        // Save the job object for later status checking
    }

    /**
     * Handles a long click on the page and delegates the URL to the
     * proper dialog if it is not null, otherwise, it tries to get the
     * URL using HitTestResult.
     *
     * @param url the url that should have been obtained from the WebView touch node
     * thingy, if it is null, this method tries to deal with it and find
     * a workaround.
     */
    private fun longClickPage(url: String?) {
        val result = webView?.hitTestResult
        val currentUrl = webView?.url
        val newUrl = result?.extra

        if (currentUrl != null && currentUrl.isSpecialUrl()) {
            if (currentUrl.isBookmarkUrl()) {
                if (url != null) {
                    dialogBuilder.showLongPressedDialogForBookmarkUrl(activity, uiController, url)
                } else if (newUrl != null) {
                    dialogBuilder.showLongPressedDialogForBookmarkUrl(activity, uiController, newUrl)
                }
            } else if (currentUrl.isDownloadsUrl()) {
                if (url != null) {
                    dialogBuilder.showLongPressedDialogForDownloadUrl(activity, uiController, url)
                } else if (newUrl != null) {
                    dialogBuilder.showLongPressedDialogForDownloadUrl(activity, uiController, newUrl)
                }
            }
        } else {
            if (url != null) {
                if (result != null) {
                    if (result.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE || result.type == WebView.HitTestResult.IMAGE_TYPE) {
                        dialogBuilder.showLongPressImageDialog(activity, uiController, url, result.extra!!, userAgent)
                    } else {
                        dialogBuilder.showLongPressLinkDialog(activity, uiController, url)
                    }
                } else {
                    dialogBuilder.showLongPressLinkDialog(activity, uiController, url)
                }
            } else if (newUrl != null) {
                if (result.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE || result.type == WebView.HitTestResult.IMAGE_TYPE) {
                    dialogBuilder.showLongPressImageDialog(activity, uiController, newUrl, result.extra!!, userAgent)
                } else {
                    dialogBuilder.showLongPressLinkDialog(activity, uiController, newUrl)
                }
            }
        }
    }

    /**
     * Determines whether or not the WebView can go
     * backward or if it as the end of its history.
     *
     * @return true if the WebView can go back, false otherwise.
     */
    fun canGoBack(): Boolean = webView?.canGoBack() == true

    /**
     * Determine whether or not the WebView can go
     * forward or if it is at the front of its history.
     *
     * @return true if it can go forward, false otherwise.
     */
    fun canGoForward(): Boolean = webView?.canGoForward() == true

    /**
     * Loads the URL in the WebView. If the proxy settings
     * are still initializing, then the URL will not load
     * as it is necessary to have the settings initialized
     * before a load occurs.
     *
     * @param url the non-null URL to attempt to load in
     * the WebView.
     */
    fun loadUrl(url: String) {
        if (isFrozen) {
            // A frozen tab asked to load something new: rebuild the WebView, drop the
            // snapshot, and let the load below be the page. Restoring first would only
            // fetch a page nobody is going to see.
            isFrozen = false
            frozenState = null
            frozenUrl = null
            frozenFormJson = null
            pendingRestore = false
            createWebView()
        }
        // Check if configured proxy is available
        if (!proxyUtils.isProxyReady(activity)) {
            return
        }

        // Before the request goes out: this site may be one he set to desktop mode, and the
        // user agent has to be right on the first request or the site answers with its phone
        // page and the mode only takes effect on a reload he did not ask for.
        applyUserAgent(url)
        runCatching { applySpeedSettings() }

        if (refuseNavigation(url) { effective -> webView?.loadUrl(effective, requestHeaders) }) {
            return
        }

        webView?.loadUrl(url, requestHeaders)
    }

    /**
     * The one place the app asks before it loads a URL itself. The client holds the tables and
     * the card, so the decision stays in one place for menus, new tabs and the address bar.
     */
    fun refuseNavigation(url: String, onProceed: (String) -> Unit): Boolean {
        val view = webView ?: return false
        val client = view.webViewClient as? SmartCookieWebClient ?: return false
        return client.refuseNavigation(view, url, onProceed)
    }

    /**
     * The OnTouchListener used by the WebView so we can
     * get scroll events and show/hide the action bar when
     * the page is scrolled up/down.
     */
    private inner class TouchListener : OnTouchListener {

        internal var location: Float = 0f
        internal var y: Float = 0f
        internal var action: Int = 0

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(view: View?, arg1: MotionEvent): Boolean {
            if (view == null) return false

            if (!view.hasFocus()) {
                view.requestFocus()
            }
            action = arg1.action
            y = arg1.y
            if (action == MotionEvent.ACTION_DOWN) {
                location = y
                // A real finger on the page, recorded for allowImagesFromPage.
                lastUserTouchAt = System.currentTimeMillis()
            } else if (action == MotionEvent.ACTION_UP) {
                val distance = y - location
                // SafeWeb: the switch on the Browser screen decides whether the strip hides
                // while he scrolls. Off means it stays put.
                if (userPreferences.hideUrlBarOnScroll) {
                    if (distance > SCROLL_UP_THRESHOLD && view.scrollY < SCROLL_UP_THRESHOLD) {
                        uiController.showActionBar()
                    } else if (distance < -SCROLL_UP_THRESHOLD) {
                        uiController.hideActionBar()
                    }
                }
                location = 0f
            }
            gestureDetector.onTouchEvent(arg1)

            return false
        }
    }

    /**
     * The SimpleOnGestureListener used by the [TouchListener]
     * in order to delegate show/hide events to the action bar when
     * the user flings the page. Also handles long press events so
     * that we can capture them accurately.
     */
    private inner class CustomGestureListener : SimpleOnGestureListener() {

        /**
         * Without this, onLongPress is not called when user is zooming using
         * two fingers, but is when using only one.
         *
         *
         * The required behaviour is to not trigger this when the user is
         * zooming, it shouldn't matter how much fingers the user's using.
         */
        private var canTriggerLongPress = true

        override fun onFling(
            e1: MotionEvent?,
            e2: MotionEvent,
            velocityX: Float,
            velocityY: Float
        ): Boolean {
            val power = (velocityY * 100 / maxFling).toInt()
            if (userPreferences.hideUrlBarOnScroll) {
                if (power < -10) {
                    uiController.hideActionBar()
                } else if (power > 15) {
                    uiController.showActionBar()
                }
            }
            return super.onFling(e1, e2, velocityX, velocityY)
        }

        override fun onLongPress(e: MotionEvent) {
            if (canTriggerLongPress) {
                val msg = webViewHandler.obtainMessage()
                if (msg != null) {
                    msg.target = webViewHandler
                    webView?.requestFocusNodeHref(msg)
                }
            }
        }

        /**
         * Is called when the user is swiping after the doubletap, which in our
         * case means that he is zooming.
         */
        override fun onDoubleTapEvent(e: MotionEvent): Boolean {
            canTriggerLongPress = false
            return false
        }

        /**
         * Is called when something is starting being pressed, always before
         * onLongPress.
         */
        override fun onShowPress(e: MotionEvent) {
            canTriggerLongPress = true
        }
    }

    /**
     * A Handler used to get the URL from a long click
     * event on the WebView. It does not hold a hard
     * reference to the WebView and therefore will not
     * leak it if the WebView is garbage collected.
     */
    private class WebViewHandler(view: SmartCookieView) : Handler() {

        private val reference: WeakReference<SmartCookieView> = WeakReference(view)

        override fun handleMessage(msg: Message) {
            super.handleMessage(msg)
            val url = msg.data?.getString("url")

            reference.get()?.longClickPage(url)
        }
    }

    companion object {

        /** How long after a real touch a page may lift the deferred-image block. */
        private const val TOUCH_WINDOW_MS = 3_000L


        private const val TAG = "SmartCookieView"

        /**
         * Asks the page what freezing must not interrupt: playing media, and form input
         * the user typed and has not sent (a value that differs from the one the page
         * loaded with). Password, hidden and file fields are never read. The field values
         * that are read ride along so a thaw can put them back.
         */
        private const val FREEZE_PROBE_JS = """
            (function() {
              var media = !!document.pictureInPictureElement;
              document.querySelectorAll('video,audio').forEach(function(m) {
                if (!m.paused && !m.ended && m.readyState > 2) media = true;
              });
              var dirty = false;
              var fields = [];
              document.querySelectorAll('input,textarea,select').forEach(function(el, i) {
                var t = (el.type || '').toLowerCase();
                if (t === 'password' || t === 'hidden' || t === 'file' ||
                    t === 'submit' || t === 'button' || t === 'image' || t === 'reset') return;
                var value, changed;
                if (t === 'checkbox' || t === 'radio') {
                  value = el.checked ? '1' : '0';
                  changed = el.checked !== el.defaultChecked;
                } else if (el.tagName === 'SELECT') {
                  value = el.value;
                  changed = false;
                  for (var j = 0; j < el.options.length; j++) {
                    if (el.options[j].selected !== el.options[j].defaultSelected) changed = true;
                  }
                } else {
                  value = el.value;
                  changed = value !== el.defaultValue;
                }
                if (changed && String(value).length > 0) dirty = true;
                if (changed && t !== 'checkbox' && t !== 'radio' && el.tagName !== 'SELECT' &&
                    String(value).length === 0 && el.defaultValue) dirty = true;
                if (value) {
                  fields.push({k: el.id || el.name || ('#' + i), t: t,
                               v: String(value).slice(0, 2000)});
                }
              });
              return JSON.stringify({
                media: media, dirty: dirty, fields: fields.slice(0, 100),
                scrollX: Math.round(window.scrollX), scrollY: Math.round(window.scrollY)
              });
            })();
        """

        const val HEADER_REQUESTED_WITH = "X-Requested-With"
        const val HEADER_WAP_PROFILE = "X-Wap-Profile"
        private const val HEADER_DNT = "DNT"
        private const val HEADER_SAVEDATA = "Save-Data"

        private val API = Build.VERSION.SDK_INT
        private val SCROLL_UP_THRESHOLD = Utils.dpToPx(10f)

        private val negativeColorArray = floatArrayOf(
                -1.0f, 0f, 0f, 0f, 255f, // red
                0f, -1.0f, 0f, 0f, 255f, // green
                0f, 0f, -1.0f, 0f, 255f, // blue
                0f, 0f, 0f, 1.0f, 0f // alpha
        )
        private val increaseContrastColorArray = floatArrayOf(
                2.0f, 0f, 0f, 0f, -160f, // red
                0f, 2.0f, 0f, 0f, -160f, // green
                0f, 0f, 2.0f, 0f, -160f, // blue
                0f, 0f, 0f, 1.0f, 0f // alpha
        )
    }
}
