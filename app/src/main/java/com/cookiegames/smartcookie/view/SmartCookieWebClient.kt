package com.cookiegames.smartcookie.view

import android.annotation.TargetApi
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.MailTo
import android.net.Uri
import com.safeweb.browser.policy.BlockPage
import com.safeweb.browser.policy.NameAdmitRule
import com.safeweb.browser.policy.NavBlockReason
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.text.TextUtils
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.webkit.*
import android.widget.*
import androidx.core.content.FileProvider
import androidx.webkit.WebViewFeature
import com.cookiegames.smartcookie.AppTheme
import com.cookiegames.smartcookie.BuildConfig
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.adblock.AdBlocker
import com.cookiegames.smartcookie.adblock.allowlist.AllowListModel
import com.cookiegames.smartcookie.browser.JavaScriptChoice
import com.cookiegames.smartcookie.browser.SiteBlockChoice
import com.cookiegames.smartcookie.constant.FILE
import com.cookiegames.smartcookie.controller.UIController
import com.cookiegames.smartcookie.database.javascript.JavaScriptDatabase
import com.cookiegames.smartcookie.database.javascript.JavaScriptRepository
import com.cookiegames.smartcookie.di.DatabaseScheduler
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.extensions.resizeAndShow
import com.cookiegames.smartcookie.extensions.snackbar
import com.cookiegames.smartcookie.js.*
import com.cookiegames.smartcookie.log.Logger
import com.cookiegames.smartcookie.preference.UserPreferences
import com.cookiegames.smartcookie.ssl.SslState
import com.cookiegames.smartcookie.ssl.SslWarningPreferences
import com.cookiegames.smartcookie.utils.IntentUtils
import com.cookiegames.smartcookie.utils.ProxyUtils
import com.cookiegames.smartcookie.utils.Utils
import com.cookiegames.smartcookie.utils.Utils.buildErrorPage
import com.safeweb.browser.policy.PolicyGate
import com.safeweb.browser.policy.PhishingGuard
import com.safeweb.browser.policy.HttpsGuard
import com.safeweb.browser.policy.ReviewVetting
import com.safeweb.browser.policy.SafeSearch
import com.safeweb.browser.policy.DomainPolicy
import com.safeweb.browser.policy.LockState
import com.safeweb.browser.policy.ObjectStorageRule
import com.safeweb.browser.policy.SiteKindRule
import com.safeweb.browser.policy.PageInspector
import com.safeweb.browser.policy.InspectionCost
import com.safeweb.browser.policy.SafeWebBridge
import com.cookiegames.smartcookie.utils.isSpecialUrl
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.reactivex.Observable
import io.reactivex.Scheduler
import io.reactivex.subjects.PublishSubject
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import java.io.*
import java.net.HttpURLConnection
import java.net.URISyntaxException
import java.net.URL
import java.util.*
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException
import javax.inject.Inject
import javax.net.ssl.HttpsURLConnection
import kotlin.math.abs

class SmartCookieWebClient(
        private val activity: Activity,
        private val smartCookieView: SmartCookieView
) : WebViewClient() {

    private val uiController: UIController
    private val intentUtils = IntentUtils(activity)
    private val emptyResponseByteArray: ByteArray = byteArrayOf()
    private var urlLoaded = ""

    /** SafeWeb's allowlist / hard-block gate. One per WebView. */
    private val gate = PolicyGate(activity)

    /** The URL the hard-block backstop last replaced, so the replacement does not loop. */
    private var policyHardBlockPage: String? = null

    private var knownUndetectedVideoUrls: Array<String> = arrayOf("xvideos.com")

    private var badsslList: MutableList<String> = ArrayList()
    private var badsslErrors: MutableList<SslError> = ArrayList<SslError>()

    // Phishing warning approvals: one exact address once, or one host for this session
    // when he ticks the box. Nothing here is stored, so nothing whitelists forever.
    private val phishingApprovedOnce = mutableSetOf<String>()
    private val phishingApprovedHosts = mutableSetOf<String>()
    private var phishingDialogFor: String? = null

    // HTTPS upgrade bookkeeping: https address -> the http address it came from and when,
    // so a failure can offer the explicit fallback and a bounce back to http is a
    // question instead of a loop. Fallback approvals are one exact address, once.
    private val upgradedFrom = mutableMapOf<String, Pair<String, Long>>()
    private val httpFallbackOnce = mutableSetOf<String>()
    private val bouncedHttpUrls = mutableSetOf<String>()

    private val titleBlocked = activity.getString(R.string.blocked_title)
    private val reloadBlocked = activity.getString(R.string.error_reload)

    private var zoomed = false
    private var first = true
    private var errored = false
    private var initScale = 0f

    private var color = "<style>body{background-color:#424242 !important;} h1{color:#ffffff !important;} .error-code{color:#e6e6e6 !important;}</style>"

    @Inject internal lateinit var proxyUtils: ProxyUtils
    @Inject internal lateinit var userPreferences: UserPreferences
    @Inject internal lateinit var sslWarningPreferences: SslWarningPreferences
    @Inject internal lateinit var whitelistModel: AllowListModel
    @Inject internal lateinit var logger: Logger
    @Inject internal lateinit var textReflowJs: TextReflow
    @Inject internal lateinit var invertPageJs: InvertPage
    @Inject internal lateinit var darkMode: DarkMode
    @Inject internal lateinit var translate: Translate
    @Inject internal lateinit var noAMP: BlockAMP
    @Inject internal lateinit var cookieBlock: CookieBlock
    @Inject internal lateinit var blockAds: BlockAds
    @Inject internal lateinit var setWidenView: SetWidenViewport
    @Inject internal lateinit var javascriptRepository: JavaScriptRepository
    @Inject @field:DatabaseScheduler internal lateinit var databaseScheduler: Scheduler
    private var adBlock: AdBlocker

    @Volatile private var isRunning = false
    private var zoomScale = 0.0f

    private var currentUrl: String = ""

    /** The page that was on screen when the current navigation started. */
    private var previousUrl: String = ""

    var sslState: SslState = SslState.None
        private set(value) {
            sslStateSubject.onNext(value)
            field = value
        }

    private var whitelistIntent = false

    private val sslStateSubject: PublishSubject<SslState> = PublishSubject.create()

    init {
        activity.injector.inject(this)
        uiController = activity as UIController
        adBlock = chooseAdBlocker()
    }

    fun sslStateObservable(): Observable<SslState> = sslStateSubject.hide()

    /** Whether data saver is in force, refreshed at page start and on preference change. */
    @Volatile
    var dataSaverActive: Boolean = false

    fun updatePreferences() {
        adBlock = chooseAdBlocker()
        dataSaverActive = runCatching {
            com.safeweb.browser.speed.Speculation.dataSaverActive(activity, userPreferences)
        }.getOrDefault(false)
    }

    fun setWhitelist(a: Boolean){
        whitelistIntent = a
    }

    /**
     * Pinned on, and it is the shipped table that does the work, in [shouldRequestBeBlocked].
     *
     * This used to return the bloom filter blocker. Constructing that one reads
     * assets/hosts.txt, a file this build no longer ships, so the very first tab threw
     * FileNotFoundException before the app drew a frame. It is a no-op now; the ad list is
     * the mmapped table.
     */
    private fun chooseAdBlocker(): AdBlocker = activity.injector.provideNoOpAdBlocker()

    /**
     * The ad filter, decided by the shipped table rather than by a bloom filter built from a
     * text list at startup: mmapped, binary searched, no parse, no heap.
     */
    private fun shouldRequestBeBlocked(
        pageUrl: String,
        requestUrl: String,
        isMainFrame: Boolean = false,
    ): Boolean {
        // What the shipped table and the rule engine do is exactly what they did before:
        // the per-site opt-out is the only switch in front of them. The "block ads" setting
        // is not applied here on purpose — changing what it means to the shipped table would
        // change blocking for a phone already in his hand.
        if (whitelistModel.isUrlAllowedAds(pageUrl)) return false
        val host = runCatching { Uri.parse(requestUrl).host?.lowercase() }.getOrNull() ?: return false
        val state = DomainPolicy.state(activity)
        if (state is DomainPolicy.PolicyState.Ready) {
            if (state.policy.adsBlocked(host)) return true
            // The downloaded lists, subresources only: navigating to a listed host as a
            // destination stays the policy gate's decision, and a host the allowlist or
            // the essentials carry is never refused here whatever a list says.
            // The downloaded lists are new, so they follow the global "block ads" switch
            // (on by default) as well as the per-site opt-out above: a setting he turns off
            // must silence the list he asked for, and only that list.
            if (!isMainFrame && userPreferences.adBlockEnabled &&
                !state.policy.explicitlyAllowed(host, false) &&
                com.safeweb.browser.filter.RemoteFilterLists.blocks(host)
            ) return true
        }
        return adBlock.isAd(requestUrl)
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        // SafeWeb: the allowlist and hard-block decision, on every request. Returning a
        // response here means the WebView never fetches the URL at all. The page's own host
        // goes with it, so a site's scripts are not treated like a stranger's.
        assetLoader.shouldInterceptRequest(request.url)?.let { return it }
        // One parse per request. pageHost() builds a Uri and lowercases a host, and this method
        // was calling it up to four times for the same request.
        val host = pageHost()
        com.safeweb.browser.policy.EngineStats.request()
        gate.intercept(request, host)?.let { return it }

        // Data saver, after the gate and never instead of it: webfonts are held back so
        // the page falls back to a system font. The block page's own bundled font comes
        // from the asset loader and is exempt, or a blocked page would lose its typeface
        // exactly when it has to explain itself.
        if (dataSaverActive && !request.isForMainFrame &&
            request.url.host != "appassets.androidplatform.net" &&
            com.safeweb.browser.speed.SpeedPolicy.isFontUrl(request.url.toString())
        ) {
            return WebResourceResponse(
                "text/plain", "utf-8", ByteArrayInputStream(emptyResponseByteArray)
            )
        }

        // The ad filter runs after the policy and only on subresources. It can make a page
        // stricter, never looser, and it never answers a main-frame navigation, because the
        // block page is the gate's answer and an empty response here would hide it.
        // The ad filter runs after the policy and only on subresources, and it is wrapped so that
        // nothing it does can take the page down: a filter that throws must let the request
        // through, not fail the load. It stays out of the way until its tables are ready.
        if (!request.isForMainFrame && userPreferences.adBlockEnabled &&
            com.safeweb.browser.filter.AdBlock.isActive(activity)
        ) {
            val startedAt = System.nanoTime()
            val blocked = try {
                !com.safeweb.browser.filter.AdBlock.allowedOn(activity, host) &&
                    com.safeweb.browser.filter.AdBlock.blocks(
                        request.url.toString(),
                        host,
                        com.safeweb.browser.filter.AdBlock.typeOf(
                            request.url.toString(),
                            request.requestHeaders?.get("Accept"),
                            request.isForMainFrame,
                        ),
                    )
            } catch (t: Throwable) {
                false
            } finally {
                com.safeweb.browser.policy.EngineStats.check(System.nanoTime() - startedAt)
            }
            if (blocked) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(emptyResponseByteArray))
            }
        }

        if (shouldRequestBeBlocked(currentUrl, request.url.toString(), request.isForMainFrame)) {
            val empty = ByteArrayInputStream(emptyResponseByteArray)
            if (request.isForMainFrame) {
                if (userPreferences.useTheme == AppTheme.LIGHT) {
                    color = ""
                }
                // No proceed button, and no "this host was already blocked once" shortcut:
                // the block page comes back on every load, not only the first one.
                return WebResourceResponse("text/html", "UTF-8", ByteArrayInputStream(Utils.buildBlockPage(activity, color, activity.resources.getString(R.string.page_blocked), activity.resources.getString(R.string.page_blocked_adblocker), request.url.toString(), false).toByteArray()))
            }
            return WebResourceResponse("text/plain", "utf-8", empty)
        }
        return super.shouldInterceptRequest(view, request)
    }

    @Suppress("OverridingDeprecatedMember")
    @TargetApi(Build.VERSION_CODES.KITKAT_WATCH)
    override fun shouldInterceptRequest(view: WebView, url: String): WebResourceResponse? {
        if (shouldRequestBeBlocked(currentUrl, url)) {
            val empty = ByteArrayInputStream(emptyResponseByteArray)
            return WebResourceResponse("text/plain", "utf-8", empty)
        }
        if(url.contains("detectPopBlock.js")){
            val empty = ByteArrayInputStream(emptyResponseByteArray)
            return WebResourceResponse("text/plain", "utf-8", empty)
        }
        return null
    }

    var name: String? = null
    var version: String? = null
    var author: String? = null
    var description: String? = null
    var requirements = ArrayList<String>(0)
    val include = ArrayList<Pattern>(0)

    private fun installExtension(text: String){
        val tx = text.replace("""\"""", """"""")
                .replace("\\n", System.lineSeparator())
                .replace("\\t", "")
                .replace("\\u003C", "<")
                .replace("""/"""", """"""")
                .replace("""//"""", """/"""")
                .replace("""\\'""", """\'""")
                .replace("""\\""""", """\""""")

        val headerRegex = Pattern.compile("\\s*//\\s*==UserScript==\\s*", Pattern.CASE_INSENSITIVE)
        val headerEndRegex = Pattern.compile("\\s*//\\s*==/UserScript==\\s*", Pattern.CASE_INSENSITIVE)
        val mainRegex = Pattern.compile("\\s*//\\s*@(\\S+)(?:\\s+(.*))?", Pattern.CASE_INSENSITIVE)

        val reader = BufferedReader(StringReader(tx))

        if (reader.readLine()?.let { headerRegex.matcher(it).matches() } != true) {
            Log.d(TAG, "Header (start) parser error")
        }

        reader.forEachLine { line ->
            val matcher = mainRegex.matcher(line)
            if (!matcher.matches()) {
                if (headerEndRegex.matcher(line).matches()) {
                    return@forEachLine
                }
            } else {
                val field = matcher.group(1)
                val value = matcher.group(2)
                if(field != null){
                    parseLine(field, value)
                }
            }
        }

        val metadataRegex: Pattern = Pattern.compile("==UserScript==(.*?)==/UserScript==", Pattern.DOTALL)

        val metadataMatcher: Matcher = metadataRegex.matcher(text)
        var code = ""

        if (metadataMatcher.find()) {
            code = text.replace(metadataMatcher.group(0), "")
        }

        val inc = TextUtils.join(",", include)
        val reqs = TextUtils.join(",", requirements)

        javascriptRepository.addJavaScriptIfNotExists(JavaScriptDatabase.JavaScriptEntry(name!!, "", version, author, inc, "", "", "", code, reqs))
                .subscribeOn(databaseScheduler)
                .subscribe { aBoolean: Boolean? ->
                    if (!aBoolean!!) {
                        logger.log("SmartCookieWebClient", "error saving script to database")
                    }
                }
    }

    private fun parseLine(field: String?, value: String?) {
        if ("name".equals(field, ignoreCase = true)) {
            name = value
        } else if ("version".equals(field, ignoreCase = true)) {
            version = value
        } else if ("author".equals(field, ignoreCase = true)) {
            author = value
        } else if ("description".equals(field, ignoreCase = true)) {
            description = value
        } else if ("require".equals(field, ignoreCase = true)) {
            if (value != null) {
                requirements.add(value)
            }
        } else if ("include".equals(field, ignoreCase = true)) {
            urlToPattern(value)?.let {
                include.add(it)
            }
        } else if ("match".equals(field, ignoreCase = true) && value != null) {
            val urlPattern = "^" + value.replace("?", "\\?").replace(".", "\\.")
                    .replace("*", ".*").replace("+", ".+")
                    .replace("://.*\\.", "://((?![\\./]).)*\\.").replace("^\\.\\*://".toRegex(), "https?://")
            urlToParsedPattern(urlPattern)?.let {
                include.add(it)
            }
        }
    }

    val TLD_REGEX = "^([^:]+://[^/]+)\\\\.tld(/.*)?\$".toRegex()
    val schemeContainsPattern: Pattern = Pattern.compile("^\\w+:", Pattern.CASE_INSENSITIVE)

    private fun urlToPattern(patternUrl: String?): Pattern? {
        if (patternUrl == null) return null
        try {
            val builder = StringBuilder(patternUrl)
            builder.toString().replace("?", "\\?").replace(".", "\\.").replace("*", ".*?").replace("+", ".+?")
            var converted = builder.toString()

            if (converted.contains(".tld", true)) {
                converted = TLD_REGEX.replaceFirst(converted, "$1(.[a-z]{1,6}){1,3}$2")
            }

            return if (schemeContainsPattern.matcher(converted).find())
                Pattern.compile("^$converted")
            else
                Pattern.compile("^\\w+://$converted")
        } catch (e: PatternSyntaxException) {
            Log.d(TAG, "Error: " + e)
        }

        return null
    }

    private fun urlToParsedPattern(patternUrl: String): Pattern? {
        try {
            val converted = if (patternUrl.contains(".tld", true)) {
                TLD_REGEX.replaceFirst(patternUrl, "$1(.[a-z]{1,6}){1,3}$2")
            } else {
                patternUrl
            }
            return Pattern.compile(converted)
        } catch (e: PatternSyntaxException) {
            Log.d(TAG, "Error: " + e)
        }

        return null
    }

    override fun onPageFinished(view: WebView, url: String) {
        // A thawed tab gets its scroll position and form values back on its first page.
        smartCookieView.onPageFinishedRestore(url)
        smartCookieView.lastActiveAtMs = android.os.SystemClock.elapsedRealtime()
        // The upgraded address answered, so it is no longer a pending upgrade: a later,
        // deliberate http visit to the same site is a fresh decision, not a bounce.
        upgradedFrom.remove(url)
        // Again once the page settles: a page that builds itself in pieces has no head to
        // append to at the first call, and the script refuses to add a second copy.
        injectCosmetic(view)
        installSpeedHooks(view, url)
        // A desktop page laid out for a phone-width viewport is unreadable, so the viewport is
        // widened to a desktop width and the page is left to scroll and zoom like one. The
        // script is idempotent, so a page that finishes more than once is not widened twice.
        if (smartCookieView.toggleDesktop) {
            view.evaluateJavascript(setWidenView.provideJs(activity), null)
        }
        recordTiming(view, url)
        // SafeWeb: the same page, read as it renders, for the shapes the tables cannot see.
        // There is no word rule any more: a page is closed for where it is or for what it
        // serves, never for a word in its text.
        inspectPage(view, url)

        if(url.contains(BuildConfig.APPLICATION_ID + "/files/homepage.html")  || url.contains(BuildConfig.APPLICATION_ID + "/files/incognito.html")) {
            val preferenceArray = arrayListOf(userPreferences.link1, userPreferences.link2, userPreferences.link3, userPreferences.link4)
            for(i in 1..4){
                view.evaluateJavascript("javascript:(function() {"
                        + "link" + i + "var = '" + preferenceArray[i - 1] + "';"
                        + "})();", null)
            }
            // The shortcuts he put on the start page are the likeliest next tap, so
            // their connections are warmed — through the gate, like everything else,
            // and only when the shortcuts are actually shown.
            if (userPreferences.showShortcuts && !smartCookieView.isIncognito) {
                for (shortcut in preferenceArray) {
                    runCatching {
                        com.safeweb.browser.speed.Speculation.consider(
                            view, activity, userPreferences, gate,
                            incognito = false, url = shortcut, currentUrl = url,
                            allowPrefetch = false,
                        )
                    }
                }
            }
        }

        // SafeWeb: no userscript installation. A page that could install a script into every
        // other page could rewrite the DOM the inspector reads, which is the one thing the
        // content rules depend on. The prompt, the store and the removal row are all gone.
        if (view.isShown) {
            uiController.updateUrl(url, false)
            showBlockedCount()

            uiController.setBackButtonEnabled(view.canGoBack())
            uiController.setForwardButtonEnabled(view.canGoForward())
            view.postInvalidate()
        }

        if(userPreferences.forceZoom){
            view.loadUrl(
                    "javascript:(function() { document.querySelector('meta[name=\"viewport\"]').setAttribute(\"content\",\"width=device-width\"); })();"
            )
        }

        if(userPreferences.translateExtension && url.contains("translatetheweb.com/")){
            val lang: String
            if(Build.VERSION.SDK_INT > 20){
                lang = Locale.getDefault().toLanguageTag()
            }
            else{
                lang = Locale.getDefault().displayLanguage
            }
            when(lang){
                "pt-BR" -> view.evaluateJavascript("lang = 'pt'; " + translate.provideJs(activity), null)
                "pt", "português" -> view.evaluateJavascript("lang = 'pt-PT'; " + translate.provideJs(activity), null)
                else -> view.evaluateJavascript("lang = '" + lang + "'; " + translate.provideJs(activity), null)
            }
        }

        if (view.title == null || view.title.isNullOrEmpty()) {
            smartCookieView.titleInfo.setTitle(activity.getString(R.string.untitled))
        } else {
            smartCookieView.titleInfo.setTitle(view.title)
        }
        if (smartCookieView.invertPage) {
            view.evaluateJavascript(invertPageJs.provideJs(activity), null)
        }
        // The JavaScript fallback is only for a WebView that cannot darken a page itself, and
        // it refuses a page that already asks for a dark theme, so a site with its own dark
        // colours is not inverted twice.
        if (userPreferences.darkModeExtension && !com.safeweb.browser.policy.WebDarkMode.platformHandlesIt()) {
            view.evaluateJavascript(
                "if (!window.matchMedia || !matchMedia('(prefers-color-scheme: dark)').matches) {" +
                    darkMode.provideJs(activity) + "}",
                null,
            )
        }

        if (userPreferences.blockMalwareEnabled) {
            val inputStream: InputStream = activity.assets.open("malware.txt")
            val inputString = inputStream.bufferedReader().use { it.readText() }
            val lines =  inputString.split(",").toTypedArray()
            if (stringContainsItemFromList(url, lines)) {
                view.settings.javaScriptEnabled = true
                if(userPreferences.useTheme == AppTheme.LIGHT){
                    color = ""
                }
                val title = activity.getString(R.string.malware_title)
                val reload = activity.getString(R.string.error_reload)
                val error = activity.getString(R.string.malware_message)

                view.loadDataWithBaseURL(null, buildErrorPage(color, title, error, reload, false), "text/html; charset=utf-8", "UTF-8", null)
                view.invalidate()
                view.settings.javaScriptEnabled = userPreferences.javaScriptEnabled
            }


            if (userPreferences.siteBlockChoice === SiteBlockChoice.WHITELIST) run {
                if (userPreferences.siteBlockNames !== "") {
                    val arrayOfURLs = userPreferences.siteBlockNames
                    val strgs: Array<String>
                    if (arrayOfURLs.contains(", ")) {
                        strgs = arrayOfURLs.split(", ".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                    } else if (arrayOfURLs.contains("," + System.getProperty("line.separator").toString())){
                        strgs = arrayOfURLs.split("," + System.getProperty("line.separator").toString().toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                    }  else{
                        strgs = arrayOfURLs.split(",".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                    }
                    if (stringContainsItemFromList(url, strgs)) {
                        if (url.contains("file:///android_asset") or url.contains("about:blank")) {
                            return
                        } else {
                            if(userPreferences.useTheme == AppTheme.LIGHT){
                                color = ""
                            }
                            view.settings.javaScriptEnabled = true
                            view.loadDataWithBaseURL(null,  buildErrorPage(color, titleBlocked, "NET::SITE_BLOCKED_BY_LIST", reloadBlocked, false),  "text/html; charset=utf-8", "UTF-8", null)
                            view.invalidate()
                            view.settings.javaScriptEnabled = userPreferences.javaScriptEnabled
                        }
                    }
                }
            }
            else if (userPreferences.siteBlockChoice === SiteBlockChoice.BLACKLIST) {
                if (userPreferences.siteBlockNames !== "") {
                    val arrayOfURLs = userPreferences.siteBlockNames
                    var strgs: Array<String> = arrayOfURLs.split(",".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                    if (arrayOfURLs.contains(", ")) {
                        strgs = arrayOfURLs.split(", ".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                    }
                    if (!stringContainsItemFromList(url, strgs)) {
                        if (url.contains("file:///android_asset") or url.contains("about:blank")) {
                            return
                        } else {
                            if(userPreferences.useTheme == AppTheme.LIGHT){
                                color = ""
                            }
                            view.settings.javaScriptEnabled = true
                            view.loadDataWithBaseURL(null, buildErrorPage(color, titleBlocked, "NET::SITE_BLOCKED_BY_LIST", reloadBlocked, false), "text/html; charset=utf-8", "UTF-8", null)
                            view.invalidate()
                            view.settings.javaScriptEnabled = userPreferences.javaScriptEnabled
                        }
                    }
                }
                uiController.tabChanged(smartCookieView)
            }
        }
        if(userPreferences.cookieBlockEnabled){
            view.evaluateJavascript(cookieBlock.provideJs(activity), null)
        }

        if(userPreferences.noAmp){
            view.evaluateJavascript(noAMP.provideJs(activity), null)
        }
    }

        fun stringContainsItemFromList(inputStr: String, items: Array<String>): Boolean {
            for (i in items.indices) {
                if (inputStr.contains(items[i])) {
                    return true
                }
            }
            return false
        }

    override fun onPageCommitVisible(view: WebView?, url: String?) {
        var jsList = emptyList<JavaScriptDatabase.JavaScriptEntry>()
        javascriptRepository.lastHundredVisitedJavaScriptEntries()
            .subscribe { list ->
                jsList = list
            }

        for(i in jsList){
            for(x in i.include!!.split(",")) {
                if (view?.url?.matches(x.toRegex()) == true) {
                    GlobalScope.launch {
                        var requirementJS = ""
                        if (!i.requirements.isNullOrEmpty()) {
                            val requirementList = (i.requirements as CharSequence).split(",").map { it.trim() }
                            try {
                                for (req in requirementList) {
                                    val requirementUrl = URL(req)
                                    val urlConnection: HttpsURLConnection = requirementUrl.openConnection() as HttpsURLConnection
                                    val br = BufferedReader(InputStreamReader(urlConnection.getInputStream()))
                                    var line: String?
                                    val builder = java.lang.StringBuilder()
                                    while (br.readLine().also { line = it } != null) {
                                        builder.append(line)
                                    }
                                    requirementJS += builder
                                }

                                activity.runOnUiThread {
                                    view.evaluateJavascript(
                                        requirementJS, null
                                    )
                                }

                            } catch (e: IOException) {
                                e.printStackTrace()
                            }

                            activity.runOnUiThread {
                                view.evaluateJavascript(
                                    i.code.replace("""\"""", """"""")
                                        .replace("\\n", System.lineSeparator())
                                        .replace("\\t", "")
                                        .replace("\\u003C", "<")
                                        .replace("""/"""", """"""")
                                        .replace("""//"""", """/"""")
                                        .replace("""\\'""", """\'""")
                                        .replace("""\\""""", """\"""""), null
                                )
                            }
                        }
                    }

                    break
                }
            }
        }
        super.onPageCommitVisible(view, url)
    }

    override fun onLoadResource(view: WebView?, url: String?) {
        //TODO: explore whether this fixes patchy js load on cached reload
        if(userPreferences.cookieBlockEnabled){
            view?.evaluateJavascript(cookieBlock.provideJs(activity), null)
        }
        super.onLoadResource(view, url)
    }

    fun isPackageInstalled(packageName: String, packageManager: PackageManager): Boolean {
        return try {
            packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    fun reloadIncludingErrorPage(view: WebView?){
        if(errored){
            view?.loadUrl(currentUrl)
        }
        else{
            view?.reload()
        }
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        // A private URL never reaches the crash breadcrumb: the crash file is shared
        // storage that outlives the session, which is exactly what private mode erases.
        if (smartCookieView.isIncognito) {
            com.safeweb.browser.policy.CrashLog.note("browser-private")
        } else {
            com.safeweb.browser.policy.CrashLog.note("browser", url)
        }
        // The top site just changed, so the third-party cookie answer for this tab is
        // re-decided before its subresources ask. The policy gate below is untouched: an
        // excepted site is still judged like any other, frame by frame.
        smartCookieView.applyThirdPartyCookiePolicy(url)
        smartCookieView.injectFingerprintFallback()
        // A new page gets the connection as it is now: auto data saver, the offline
        // cache mode and the badge all follow from this.
        runCatching { smartCookieView.applySpeedSettings() }
        com.safeweb.browser.policy.EngineStats.reset()
        injectCosmetic(view)
        injectBidi(view)
        errored = true
        if(isPackageInstalled(activity.resources.getString(R.string.ytdl_package_name), activity.packageManager) && stringContainsItemFromList(url, knownUndetectedVideoUrls)){
            activity.findViewById<FrameLayout>(R.id.download_button).visibility = View.VISIBLE
        }
        else{
            activity.findViewById<FrameLayout>(R.id.download_button).visibility = View.GONE
        }

        if(view.settings.userAgentString!!.contains("wv")){
            view.settings.userAgentString = view.settings.userAgentString?.replace("; wv", "")
        }
        zoomed = false
        first = true
        // What was on screen before this navigation. A document a page hands the browser
        // carries no address of its own, so the page that made it is the only thing to judge.
        previousUrl = currentUrl
        currentUrl = url
        // A new document: the per-page count and the re-check budget start again.
        gate.resetBlockedCount()
        // A host on no list loads behind the cover while the inspector decides. The timeout is
        // ours, not the page's: a page that never fires its load event cannot hold the cover.
        val provisionalHost = runCatching { Uri.parse(url).host }.getOrNull()
            ?.lowercase()?.trimEnd('.')
        if (gate.isProvisional(provisionalHost)) {
            showDecisionCover(view)
            val token = Runnable {
                if (gate.isProvisional(provisionalHost)) {
                    gate.endProvisional(provisionalHost)
                    view.stopLoading()
                    showPolicyPage(view, url, NavBlockReason.NOT_LISTED)
                }
            }
            decisionToken = token
            decisionHandler.postDelayed(token, decisionTimeoutMs)
        }
        recheckCount = 0
        lastRecheckAt = 0L
        // SafeWeb: a hard-blocked page must never paint. shouldInterceptRequest is the
        // gate; this catches a main-frame navigation that reached the WebView by a route
        // the intercept did not see. The guard keeps the replacement from re-entering.
        if (url != policyHardBlockPage) {
            gate.hardBlockPage(url)?.let { blockedHtml ->
                policyHardBlockPage = url
                view.stopLoading()
                view.loadDataWithBaseURL(url, blockedHtml, "text/html", "utf-8", url)
                return
            }
        }
        // A data: or blob: document as the page itself. shouldOverrideUrlLoading refuses
        // those when a link is tapped, and refuseNavigation when the app loads an address,
        // but neither is asked for a server redirect to one or for the first load of a popup
        // window, and shouldInterceptRequest never sees them at all: they make no http
        // request. This is the backstop for those routes. Our own pages never arrive this
        // way (they are loaded with an http base or none, which reads as about:blank), and
        // data:/blob: as a subresource (an image, a font, a download) is untouched.
        // A blob: document is the ordinary way a page shows a preview it built itself: a
        // bank statement, an invoice, a PDF. It carries no address, so the page that made it
        // is the only thing to judge, and a document minted by a page nobody opened is the
        // one that is refused.
        val lowerUrl = url.lowercase()
        if (lowerUrl.startsWith("data:") || lowerUrl.startsWith("blob:")) {
            if (!previousPageAllowed()) {
                view.stopLoading()
                showPolicyPage(view, url, NavBlockReason.SCHEME, baseUrl = ASSET_BASE)
                return
            }
        }
        // The backstop for the routes refuseNavigation never sees — a server redirect chain,
        // a form, a script navigation. The gate above has already had its say, so what is
        // left is the lookalike warning and the https upgrade, in that order: a fake address
        // is asked about before it is made secure-looking.
        if (guardStartedPage(view, url)) return
        view.settings.javaScriptEnabled = userPreferences.javaScriptEnabled

        if(userPreferences.noAmp){
            view.evaluateJavascript(noAMP.provideJs(activity), null)
            if(url.contains("&ampcf=1")){
                view.evaluateJavascript("window.location.replace(\"" + url.replace("&ampcf=1", "") + "\");", null)
            }
        }

            if(url.contains(BuildConfig.APPLICATION_ID + "/files/homepage.html")){
                view.evaluateJavascript("""(function() {
                return localStorage.getItem("shouldUpdate");
                })()""".trimMargin()) {
                    if(it.substring(1, it.length - 1) == "yes"){
                        view.evaluateJavascript("""(function() {
                                return localStorage.getItem("link1");
                                })()""".trimMargin()) {
                            userPreferences.link1 = it.substring(1, it.length - 1)
                            view.evaluateJavascript("""(function() {
                                                    localStorage.setItem("shouldUpdate", "no");
                                                    })()"""){}
                        }
                        view.evaluateJavascript("""(function() {
                            return localStorage.getItem("link2");
                            })()""".trimMargin()) {
                            userPreferences.link2 = it.substring(1, it.length - 1)
                            view.evaluateJavascript("""(function() {
                                            localStorage.setItem("shouldUpdate", "no");
                                            })()"""){}
                        }
                        view.evaluateJavascript("""(function() {
                            return localStorage.getItem("link3");
                            })()""".trimMargin()) {
                            userPreferences.link3 = it.substring(1, it.length - 1)
                            view.evaluateJavascript("""(function() {
                                            localStorage.setItem("shouldUpdate", "no");
                                            })()"""){}
                        }
                        view.evaluateJavascript("""(function() {
                            return localStorage.getItem("link4");
                            })()""".trimMargin()) {
                            userPreferences.link4 = it.substring(1, it.length - 1)
                            view.evaluateJavascript("""(function() {
                                            localStorage.setItem("shouldUpdate", "no");
                                            })()"""){}
                        }
                        Handler(Looper.getMainLooper()).postDelayed({
                            uiController.newTabButtonClicked()
                        }, 100)
                    }
                }
        }
        if (userPreferences.javaScriptChoice === JavaScriptChoice.BLACKLIST) {
            if (userPreferences.javaScriptBlocked !== "" && userPreferences.javaScriptBlocked !== " ") {
                val arrayOfURLs = userPreferences.javaScriptBlocked
                var strgs: Array<String> = arrayOfURLs.split(",".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                if (arrayOfURLs.contains(", ")) {
                    strgs = arrayOfURLs.split(", ".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                }
                if (!stringContainsItemFromList(url, strgs)) {
                    if (url.contains("file:///android_asset") or url.contains("about:blank")) {
                        return
                    } else {
                        view.settings.javaScriptEnabled = false
                    }
                }
                else{ return }
            }
        }
        else  if (userPreferences.javaScriptChoice === JavaScriptChoice.WHITELIST) run {
            if (userPreferences.javaScriptBlocked !== "" && userPreferences.javaScriptBlocked !== " ") {
                val arrayOfURLs = userPreferences.javaScriptBlocked
                var strgs: Array<String> = arrayOfURLs.split(",".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                if (arrayOfURLs.contains(", ")) {
                    strgs = arrayOfURLs.split(", ".toRegex()).dropLastWhile({ it.isEmpty() }).toTypedArray()
                }
                if (stringContainsItemFromList(url, strgs)) {
                    if (url.contains("file:///android_asset") or url.contains("about:blank")) {
                        return
                    } else {
                        view.settings.javaScriptEnabled = false
                    }
                }
                else{
                    return
                }
            }
        }

        if(url.contains("https://homepage")){
            uiController.newTabButtonClicked()
            uiController.tabCloseClicked(0)
        }

        // Only set the SSL state if there isn't an error for the current URL.
        if (!badsslList.contains(url)) {
            sslState = if (URLUtil.isHttpsUrl(url)) {
                SslState.Valid
            } else {
                SslState.None
            }
        } else{
            sslState = SslState.Invalid(badsslErrors[badsslList.indexOf(url)])
        }

        smartCookieView.titleInfo.setFavicon(null)
        if (smartCookieView.isShown) {
            uiController.updateUrl(url, true)
            uiController.showActionBar()
            uiController.showActionBar()
        }
        uiController.tabChanged(smartCookieView)
    }

    override fun onReceivedHttpAuthRequest(
            view: WebView,
            handler: HttpAuthHandler,
            host: String,
            realm: String
    ) {
        MaterialAlertDialogBuilder(activity).apply {
            val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_auth_request, null)

            val realmLabel = dialogView.findViewById<TextView>(R.id.auth_request_realm_textview)
            val name = dialogView.findViewById<EditText>(R.id.auth_request_username_edittext)
            val password = dialogView.findViewById<EditText>(R.id.auth_request_password_edittext)

            realmLabel.text = activity.getString(R.string.label_realm, realm)

            setView(dialogView)
            setTitle(R.string.title_sign_in)
            setCancelable(true)
            setPositiveButton(R.string.title_sign_in) { _, _ ->
                val user = name.text.toString()
                val pass = password.text.toString()
                handler.proceed(user.trim(), pass.trim())
                logger.log(TAG, "Attempting HTTP Authentication")
            }
            setNegativeButton(R.string.action_cancel) { _, _ ->
                handler.cancel()
            }
        }.resizeAndShow()
    }

    /**
     * The same upgrade-failure fallback as [onReceivedError], from the callback that fires on
     * current WebViews. The deprecated overload is not called for every failure any more, and
     * never for an HTTP status error, so the warning he gets when an upgraded address answers
     * badly must not depend on it.
     */
    override fun onReceivedHttpError(
        view: WebView,
        request: android.webkit.WebResourceRequest,
        errorResponse: android.webkit.WebResourceResponse,
    ) {
        val failingUrl = runCatching { request.url.toString() }.getOrNull()
        val upgradedFromHttp = failingUrl?.let { upgradedFrom[it]?.first }
        if (upgradedFromHttp != null && request.isForMainFrame) {
            upgradedFrom.remove(failingUrl)
            bouncedHttpUrls.add(upgradedFromHttp)
            view.stopLoading()
            showHttpWarning(view, upgradedFromHttp, downgrade = false,
                onBack = { goBackOrBlank(view) }) {
                httpFallbackOnce.add(upgradedFromHttp)
                view.loadUrl(upgradedFromHttp)
            }
            return
        }
        super.onReceivedHttpError(view, request, errorResponse)
    }

    override fun onReceivedError(webview: WebView, errorCode: Int, error: String, failingUrl: String) {
        val upgradedFromHttp = upgradedFrom[failingUrl]?.first
        if (upgradedFromHttp != null && HttpsGuard.isUpgradeFailure(errorCode)) {
            upgradedFrom.remove(failingUrl)
            bouncedHttpUrls.add(upgradedFromHttp)
            webview.stopLoading()
            showHttpWarning(webview, upgradedFromHttp, downgrade = false,
                onBack = { goBackOrBlank(webview) }) {
                httpFallbackOnce.add(upgradedFromHttp)
                webview.loadUrl(upgradedFromHttp)
            }
            return
        }
        if(errorCode != -1) {
            errored = true
            Thread.sleep(500)
            webview.settings.javaScriptEnabled = true
            if (userPreferences.useTheme == AppTheme.LIGHT) {
                color = ""
            }
            val reloadCode = "window.location.href = '" + failingUrl + "';"
            val title = activity.getString(R.string.error_title)
            val reload = activity.getString(R.string.error_reload)
            webview.loadUrl("about:blank")
            webview.loadDataWithBaseURL(failingUrl, buildErrorPage(color, title, error, reload, true, reloadCode), "text/html", "UTF-8", null)
            uiController.updateUrl(failingUrl, false)
            currentUrl = failingUrl
            urlLoaded = failingUrl
            webview.settings.javaScriptEnabled = userPreferences.javaScriptEnabled
        }

    }

    override fun onScaleChanged(view: WebView, oldScale: Float, newScale: Float) {
        if (first) {
            initScale = newScale
            first=false
            zoomed = false
        }
        else {
            if (newScale>oldScale) {
                zoomed = true
            }
            else {
                if (newScale<initScale) {
                    zoomed = false
                }
            }
        }

      if (view.isShown && smartCookieView.userPreferences.textReflowEnabled) {
            if (isRunning)
                return
            val changeInPercent = abs(100 - 100 / zoomScale * newScale)
            if (changeInPercent > 2.5f && !isRunning) {
                isRunning = view.postDelayed({
                    zoomScale = newScale

                    val textScale = (newScale / initScale)
                    view.evaluateJavascript(textReflowJs.provideJs(activity) + textScale.toString() + " + 'px'; }());") { isRunning = false }
                }, 100)
            }
            else{
                view.evaluateJavascript(textReflowJs.provideJs(activity) + "window.document.documentElement.clientWidth + 'px'; }());") { isRunning = false }
            }
        }
    }

    override fun onReceivedSslError(webView: WebView, handler: SslErrorHandler, error: SslError) {

        badsslList.add(error.url)
        badsslErrors.add(error)

        sslState = SslState.Invalid(error)

        // A remembered choice is for this session only, and only when he ticked the box.
        when (sslWarningPreferences.recallBehaviorForDomain(error.url)) {
            SslWarningPreferences.Behavior.PROCEED -> return handler.proceed()
            SslWarningPreferences.Behavior.CANCEL -> return handler.cancel()
            null -> Unit
        }

        // Never a silent bypass. The old code proceeded on its own when the warning switch
        // was off; off now means the site is blocked without the dialog, and he is told.
        if (!userPreferences.ssl) {
            handler.cancel()
            val host = HttpsGuard.hostOfUrl(error.url) ?: error.url
            Toast.makeText(
                activity,
                activity.getString(R.string.safeweb_ssl_blocked, host),
                Toast.LENGTH_LONG,
            ).show()
            return
        }

        val errorCodeMessageCodes = getAllSslErrorMessageCodes(error)
            .ifEmpty { listOf(R.string.message_certificate_invalid) }
        val reasons = StringBuilder()
        for (messageCode in errorCodeMessageCodes) {
            reasons.append("\n - ").append(activity.getString(messageCode))
        }
        val certificate = error.certificate
        val detail = if (certificate != null) {
            val dateFormat = android.text.format.DateFormat.getDateFormat(activity)
            activity.getString(
                R.string.safeweb_ssl_detail,
                certificate.issuedTo.cName ?: "",
                certificate.issuedBy.cName ?: "",
                dateFormat.format(certificate.validNotAfterDate),
            )
        } else {
            ""
        }
        val host = HttpsGuard.hostOfUrl(error.url) ?: error.url
        val alertMessage = activity.getString(
            R.string.safeweb_ssl_body,
            host,
            reasons.toString() + detail + "\n\n",
        )

        MaterialAlertDialogBuilder(activity).apply {
            val view = LayoutInflater.from(activity).inflate(R.layout.dialog_ssl_warning, null)
            val dontAskAgain = view.findViewById<CheckBox>(R.id.checkBoxDontAskAgain)
            setTitle(R.string.safeweb_ssl_title)
            setMessage(alertMessage)
            setCancelable(true)
            setView(view)
            setOnCancelListener { handler.cancel() }
            setNegativeButton(R.string.action_back) { _, _ ->
                if (dontAskAgain.isChecked) {
                    sslWarningPreferences.rememberBehaviorForDomain(
                        error.url,
                        SslWarningPreferences.Behavior.CANCEL,
                    )
                }
                handler.cancel()
            }
            setPositiveButton(R.string.safeweb_ssl_proceed) { _, _ ->
                if (dontAskAgain.isChecked) {
                    sslWarningPreferences.rememberBehaviorForDomain(
                        error.url,
                        SslWarningPreferences.Behavior.PROCEED,
                    )
                }
                handler.proceed()
                webView.clearSslPreferences()
            }
        }.resizeAndShow()
    }

    override fun onFormResubmission(view: WebView, dontResend: Message, resend: Message) {
        MaterialAlertDialogBuilder(activity).apply {
            setTitle(activity.getString(R.string.title_form_resubmission))
            setMessage(activity.getString(R.string.message_form_resubmission))
            setCancelable(true)
            setPositiveButton(activity.getString(R.string.action_yes)) { _, _ ->
                resend.sendToTarget()
            }
            setNegativeButton(activity.getString(R.string.action_no)) { _, _ ->
                dontResend.sendToTarget()
            }
        }.resizeAndShow()

    }

    /**
     * The renderer died. Without this override the platform kills the whole app, which is what
     * "it returns to the home screen" looks like from his side: a heavy page, or a page that
     * runs a proxy bundle, can take the renderer down on a 4 GB phone and the browser goes with
     * it. Returning true says the app handled it, so the process stays alive; the tab is rebuilt
     * from scratch rather than left half dead.
     */
    override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
        runCatching {
            com.safeweb.browser.CrashLog.record(
                activity.applicationContext,
                RuntimeException("WebView renderer gone, crashed=${detail.didCrash()}"),
            )
        }
        runCatching { hideDecisionCover() }
        runCatching { view.destroy() }
        runCatching {
            activity.runOnUiThread {
                if (!activity.isFinishing) activity.recreate()
            }
        }
        return true
    }

    @TargetApi(Build.VERSION_CODES.LOLLIPOP)
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
        shouldOverrideLoading(view, request.url.toString()) || super.shouldOverrideUrlLoading(view, request)

    @Suppress("OverridingDeprecatedMember", "DEPRECATION")
    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
        shouldOverrideLoading(view, url) || super.shouldOverrideUrlLoading(view, url)

    private fun shouldOverrideLoading(view: WebView, url: String): Boolean {
        // The site may be one he set to desktop mode, and the user agent has to be right before
        // the request leaves or the site answers with its phone page.
        smartCookieView.applyUserAgent(url)

        // SafeWeb block-page links (password, countdown, AI, back). These never load.
        if (handleSafeWebUrl(view, url)) {
            return true
        }

        // SafeSearch is not optional: every search navigation carries the strict value,
        // including links that try to switch it off.
        val forcedSearch = SafeSearch.enforce(url)
        if (forcedSearch != url) {
            view.loadUrl(forcedSearch)
            return true
        }

        // A page cannot hand the phone an app, a store link or a data: document. Only the
        // schemes a browser needs are followed; everything else is refused here.
        if (refuseScheme(url)) return true

        // Every web navigation is decided before it starts: the gate's refusal card, the
        // lookalike warning, the https upgrade, the shortener's destination. A link to
        // the page already showing is a reload and is left to the onPageStarted backstop.
        if ((url.startsWith("http://") || url.startsWith("https://")) && url != view.url &&
            refuseNavigation(view, url) { effective -> view.loadUrl(effective) }
        ) return true

        // Check if configured proxy is available
        if (!proxyUtils.isProxyReady(activity)) {
            // User has been notified
            return true
        }

        val headers = smartCookieView.requestHeaders

        // A composer and a dialer cannot render a page, so mailto: and tel: are not a way out
        // of the browser and they stay.
        if (url.startsWith("mailto:") || url.startsWith("tel:")) {
            return isMailOrIntent(url, view)
        }

        // Everything else that is not a web page is refused here, with the card: intent://,
        // market://, any custom scheme. SafeWeb never hands a link to another app, and a dead
        // link that does nothing is worse than one that says why.
        if (!URLUtil.isNetworkUrl(url) && !URLUtil.isAboutUrl(url) && !URLUtil.isDataUrl(url) &&
            !URLUtil.isJavaScriptUrl(url) && !URLUtil.isFileUrl(url)) {
            refuseScheme(view, url)
            return true
        }

        return continueLoadingUrl(view, url, headers)
    }

    /** Says why a link that is not a web page was refused, on the one surface that says it. */
    private fun refuseScheme(view: WebView, url: String) {
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull()
            ?: url.substringBefore(':').lowercase()
        showRefusal(view, host, url, NavBlockReason.SCHEME)
    }

    private fun continueLoadingUrl(webView: WebView, url: String, headers: Map<String, String>): Boolean {
        // A data: document and a javascript: bookmarklet are not pages this browser loads: the
        // first is a document nobody vetted and the second runs code in whatever page is open.
        if (!URLUtil.isNetworkUrl(url)
                && !URLUtil.isFileUrl(url)
                && !URLUtil.isAboutUrl(url)) {
            webView.stopLoading()
            return true
        }
        return when {
            headers.isEmpty() -> false
            else -> {
                webView.loadUrl(url, headers)
                true
            }
        }
    }

    private fun isMailOrIntent(url: String, view: WebView): Boolean {
        if (url.startsWith("mailto:")) {
            val mailTo = MailTo.parse(url)
            val i = Utils.newEmailIntent(mailTo.to, mailTo.subject, mailTo.body, mailTo.cc)
            activity.startActivity(i)
            view.reload()
            return true
        }
        else if (url.startsWith("tel:")){
            val intent = Intent(Intent.ACTION_DIAL)
            intent.data = Uri.parse(url)
            activity.startActivity(intent)
            return true
        }
        else if (url.startsWith("intent://") || url.startsWith("gh4b://") || url.contains("://oauth")) {
            // SafeWeb never launches another app for a link: intent:// and oauth-shaped
            // intents are refused with the card in shouldOverrideUrlLoading instead.
            return false
        }
        else if (false) {
            val intent: Intent? = null

            if (intent != null) {
                return true
            }
        } else if (URLUtil.isFileUrl(url) && !url.isSpecialUrl()) {
            val file = File(url.replace(FILE, ""))

            if (file.exists()) {
                val newMimeType = MimeTypeMap.getSingleton().getMimeTypeFromExtension(Utils.guessFileExtension(file.toString()))

                // A page is not a document: opening a downloaded .html in the system handler
                // is a browser launch, which is the escape this build closes. Unknown types
                // are refused for the same reason.
                if (!isDocumentType(newMimeType)) {
                    refuseScheme(view, url)
                    return true
                }

                val intent = Intent(Intent.ACTION_VIEW)
                intent.flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
                val contentUri = FileProvider.getUriForFile(activity, BuildConfig.APPLICATION_ID + ".fileprovider", file)
                intent.setDataAndType(contentUri, newMimeType)

                // The extension said "document", but the bytes get the last word: a program
                // or a script wearing a .pdf name asks first, like a download does, instead
                // of being handed straight to whatever opens PDFs.
                com.safeweb.browser.download.DownloadSafetyGate.checkThen(
                    activity = activity,
                    fileName = file.name,
                    mime = newMimeType,
                    sourceUrl = null,
                    uri = null,
                    file = file,
                    onOpen = {
                        try {
                            activity.startActivity(intent)
                        } catch (e: Exception) {
                            println("SmartCookieWebClient: cannot open downloaded file")
                        }
                    },
                    onDelete = { runCatching { file.delete() } },
                )

            } else {
                activity.snackbar(R.string.message_open_download_fail)
            }
            return true
        }
        return false
    }

    /** Documents open outside, pages do not. */
    private fun isDocumentType(mime: String?): Boolean {
        if (mime.isNullOrBlank()) return false
        val type = mime.lowercase()
        if (type == "text/html" || type == "application/xhtml+xml") return false
        return type.startsWith("image/") ||
            type.startsWith("text/") ||
            type == "application/pdf" ||
            type.startsWith("application/msword") ||
            type.startsWith("application/vnd.openxmlformats") ||
            type.startsWith("application/vnd.oasis.opendocument") ||
            type.startsWith("application/vnd.ms-") ||
            type == "application/rtf"
    }

    private fun getAllSslErrorMessageCodes(error: SslError): List<Int> {
        val errorCodeMessageCodes = ArrayList<Int>(1)

        if (error.hasError(SslError.SSL_DATE_INVALID)) {
            errorCodeMessageCodes.add(R.string.message_certificate_date_invalid)
        }
        if (error.hasError(SslError.SSL_EXPIRED)) {
            errorCodeMessageCodes.add(R.string.message_certificate_expired)
        }
        if (error.hasError(SslError.SSL_IDMISMATCH)) {
            errorCodeMessageCodes.add(R.string.message_certificate_domain_mismatch)
        }
        if (error.hasError(SslError.SSL_NOTYETVALID)) {
            errorCodeMessageCodes.add(R.string.message_certificate_not_yet_valid)
        }
        if (error.hasError(SslError.SSL_UNTRUSTED)) {
            errorCodeMessageCodes.add(R.string.message_certificate_untrusted)
        }
        if (error.hasError(SslError.SSL_INVALID)) {
            errorCodeMessageCodes.add(R.string.message_certificate_invalid)
        }

        return errorCodeMessageCodes
    }

    /**
     * Handles the safeweb:// links the block page offers. Nothing here can be reached
     * from a web page: the scheme only appears on pages this app generated.
     */
    private fun handleSafeWebUrl(view: WebView, url: String): Boolean {
        val command = gate.parseCommand(url) ?: return false
        when (command) {
            // Back means "take this off the screen". With history that is a real step back; over
            // the start page there is no history to step to, so it lifts the card instead of
            // leaving him stuck on a page whose only button does nothing.
            is PolicyGate.Command.Back -> if (view.canGoBack()) {
                smartCookieView.goBack()
            } else {
                view.evaluateJavascript(
                    "(function(){var o=document.getElementById('safeweb-block');" +
                            "if(o&&o.remove){o.remove();}})()",
                    null,
                )
            }
            // Dismiss takes off whatever we put on the page: the notice card and the refusal
            // card alike. The card's own Go back comes here, so it never navigates or reloads.
            is PolicyGate.Command.Dismiss -> view.evaluateJavascript(
                "(function(){var n=document.getElementById('safeweb-notice');if(n&&n.remove){n.remove();}" +
                        "var o=document.getElementById('safeweb-block');if(o&&o.remove){o.remove();}})()",
                null
            )
            is PolicyGate.Command.Unlock -> when (command.kind) {
                PolicyGate.Command.Unlock.Kind.PASSWORD -> promptForPassword(command.host)
                PolicyGate.Command.Unlock.Kind.PASS -> promptForSuspectPass(command.host)
                PolicyGate.Command.Unlock.Kind.REVIEW -> reviewSite(command.host, command.url)
                PolicyGate.Command.Unlock.Kind.CANCEL -> cancelWaitEntry(command.host)
                PolicyGate.Command.Unlock.Kind.WAIT -> startWaitEntry(command.host)
                PolicyGate.Command.Unlock.Kind.ALLOW -> confirmAllowForGood(command.host)
                PolicyGate.Command.Unlock.Kind.BLOCK -> confirmPermanentBlock(command.host)
            }
        }
        return true
    }

    /** The block button is final, so it asks once and says so. */
    private fun confirmPermanentBlock(host: String) {
        MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.safeweb_block_permanent_title))
                .setMessage(activity.getString(R.string.safeweb_block_permanent_message, host))
                .setPositiveButton(activity.getString(R.string.safeweb_block_permanent_confirm)) { _, _ ->
                    gate.lock().blockPermanently(host)
                    smartCookieView.reload()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    /**
     * "Check this site again": the address check, run here, with nothing sent anywhere. It
     * passes on facts about the address only, so a page cannot talk its way open. A pass
     * opens the site and records it as opened by the check; a fail says, in one plain
     * sentence, which test it did not meet.
     */
    private fun reviewSite(host: String, url: String) {
        val state = DomainPolicy.state(activity)
        val policy = (state as? DomainPolicy.PolicyState.Ready)?.policy
        if (policy == null) {
            activity.snackbar(R.string.safeweb_review_not_ready)
            return
        }
        when (val verdict = ReviewVetting.check(
            activity, host, url, policy, gate.lock().isAllowed(host)
        )) {
            is ReviewVetting.Verdict.Pass -> {
                gate.lock().openByReview(host)
                smartCookieView.reload()
            }
            is ReviewVetting.Verdict.Fail -> showReviewFail(host, verdict.message)
        }
    }

    /**
     * The address check said no, so the site stays closed and the line says which test it did
     * not meet. The one thing on offer is shortening the wait to an hour, once per host and
     * behind the password: without that it would be a way to skip the wait he chose by tapping
     * twice, and pressing it again does nothing.
     */
    private fun showReviewFail(host: String, message: Int) {
        val lockState = gate.lock()
        val builder = MaterialAlertDialogBuilder(activity)
            .setTitle(activity.getString(R.string.safeweb_review_title))
            .setMessage(activity.getString(message))
        if (lockState.hasPassword() && lockState.waitCanBeShortened(host)) {
            builder.setPositiveButton(activity.getString(R.string.safeweb_review_shorten)) { _, _ ->
                askPassword(activity.getString(R.string.safeweb_review_shorten_note)) { state, _ ->
                    state.shortenWait(host)
                    smartCookieView.reload()
                }
            }
            builder.setNegativeButton(android.R.string.cancel, null)
        } else {
            builder.setPositiveButton(android.R.string.ok, null)
        }
        builder.show()
    }

    /**
     * Hides the in-page ad containers, once per document. The stylesheet is built in Kotlin from
     * the shipped selector list and handed to the page as one string; the matching is the CSS
     * engine's work, not ours.
     */
    /**
     * Asks the page what its own Performance API says and keeps the last reading, so the hidden
     * readout in Protection can show it. Nothing here is timed by us.
     */
    private fun recordTiming(view: WebView, url: String) {
        // The timing record stores the host and warms it next launch. A private host
        // must do neither, so private pages are never measured into it.
        if (smartCookieView.isIncognito) return
        val host = runCatching { Uri.parse(url).host }.getOrNull()?.lowercase() ?: return
        val filterOn = userPreferences.cosmeticFilterEnabled
        runCatching {
            view.evaluateJavascript(com.safeweb.browser.policy.PageTiming.script()) { reading ->
                com.safeweb.browser.policy.PageTiming.record(activity, host, reading, filterOn)
            }
        }
    }

    /**
     * Per-block Arabic/English direction fixing. Presentation only, after the gate has already
     * decided the page may load; the script's MutationObserver keeps streamed AI answers fixed
     * as they arrive. Only http/https pages: internal pages declare their own direction.
     */
    private fun injectBidi(view: WebView) {
        com.safeweb.browser.policy.BidiFix.remember(view)
        if (!userPreferences.bidiFixEnabled) return
        val url = view.url ?: return
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        view.evaluateJavascript(com.safeweb.browser.policy.BidiFix.script(), null)
    }

    private fun injectCosmetic(view: WebView) {
        if (!userPreferences.cosmeticFilterEnabled) return
        val host = runCatching { view.url?.let { Uri.parse(it).host } }.getOrNull()
        val script = com.safeweb.browser.policy.CosmeticFilter.styleScript(host)
        if (script.isEmpty()) return
        view.evaluateJavascript(script, null)
    }

    private fun promptForPassword(host: String) = askPassword(null) { lockState, proof ->
        // SafeWeb: the password opens the site and records it as allowed. No timer, no expiry.
        lockState.allowHost(host, proof)
        smartCookieView.reload()
    }

    /**
     * The one-list page. A single adult-list flag can be wrong, so the password is the way
     * past a false positive, but it is the only way and it buys one short window: the pass
     * is kept in memory, nothing is added to the allowlist, and it is gone when the window
     * ends or when SafeWeb is closed.
     */
    private fun promptForSuspectPass(host: String) = askPassword(
        activity.getString(R.string.safeweb_suspect_pass_message, LockState.SUSPECT_PASS_MINUTES)
    ) { lockState, proof ->
        lockState.grantSessionPass(host, proof)
        smartCookieView.reload()
    }

    private fun askPassword(note: String?, onOk: (LockState, LockState.PasswordProof) -> Unit) {
        val lockState = gate.lock()
        if (!lockState.hasPassword()) {
            activity.snackbar(R.string.safeweb_no_password_set)
            return
        }
        // Five wrong tries already cost a wait, and the wait is checked before the field is
        // even shown: there is nothing to guess at while it runs.
        val locked = lockState.passwordLockRemaining()
        if (locked > 0) {
            showLockout(locked)
            return
        }
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
        val input = dialogView.findViewById<EditText>(R.id.dialog_edit_text)
        input.setHint(R.string.safeweb_password_hint)
        val builder = MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.safeweb_enter_password))
                .setView(dialogView)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
        if (note != null) builder.setMessage(note)
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                when (val attempt = lockState.attemptPassword(input.text.toString())) {
                    is LockState.Attempt.Ok -> {
                        dialog.dismiss()
                        onOk(lockState, attempt.proof)
                    }
                    is LockState.Attempt.Wrong -> {
                        input.setText("")
                        dialog.setMessage(activity.getString(R.string.safeweb_tries_left, attempt.triesLeft))
                    }
                    is LockState.Attempt.Locked -> {
                        dialog.dismiss()
                        showLockout(attempt.remainingMs)
                    }
                }
            }
        }
        dialog.show()
    }

    /** The wait after five wrong tries: counted down in the dialog, with nothing to type. */
    private fun showLockout(remainingMs: Long) {
        val dialog = MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.safeweb_lockout_title))
                .setMessage(activity.getString(R.string.safeweb_lockout_message, clock(remainingMs)))
                .setPositiveButton(android.R.string.ok, null)
                .create()
        val timer = object : android.os.CountDownTimer(remainingMs.coerceAtLeast(1000L), 1000L) {
            override fun onTick(msUntilFinished: Long) {
                dialog.setMessage(activity.getString(R.string.safeweb_lockout_message, clock(msUntilFinished)))
            }

            override fun onFinish() {
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener { timer.cancel() }
        dialog.show()
        timer.start()
    }

    private fun clock(ms: Long): String {
        val total = (ms + 999L) / 1000L
        val minutes = total / 60L
        val seconds = total % 60L
        return if (minutes > 0) String.format(java.util.Locale.US, "%d:%02d", minutes, seconds)
        else String.format(java.util.Locale.US, "%d", seconds)
    }

    /** The countdown route: he chose the wait, so the page shows the time left from now on. */
    private fun startWaitEntry(host: String) {
        gate.lock().startUnlistedWait(host)
        smartCookieView.reload()
    }

    private fun cancelWaitEntry(host: String) {
        // A long wait started by an older build is cancelled the same way: it goes, the site
        // stays blocked, and nothing opens.
        gate.lock().clearCountdown(host)
        // Cancelling an entry keeps the site blocked: it does not open it and it does not
        // start the wait again, it just takes the site off the waiting list.
        gate.lock().cancelEntry(host)
        smartCookieView.reload()
    }

    /**
     * "Allow this site for good" is final, so it asks once, and asks for the password when
     * there is one: a permanent allow must not be cheaper than the wait it replaces.
     */
    private fun confirmAllowForGood(host: String) {
        val lockState = gate.lock()
        if (!lockState.hasPassword()) {
            // No password is not permission. A permanent allow made while there is nobody to
            // ask is the door that opens the moment the app data is cleared, so it refuses
            // here and points at the screen where a password is set.
            activity.snackbar(R.string.safeweb_no_password_set)
            return
        }
        MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.safeweb_allow_permanent_title))
                .setMessage(activity.getString(R.string.safeweb_allow_permanent_message, host))
                .setPositiveButton(activity.getString(R.string.safeweb_allow_permanent_confirm)) { _, _ ->
                    promptForPassword(host)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    /** His own allow decision from the decision list: remembered, not a one-time pass. */
    companion object {

        private const val TAG = "SmartCookieWebClient"

        /** How long a password or an AI verdict opens a host for. */
        private const val PASSWORD_PASS_MINUTES = 15

        /** Where the block page's own assets live: the asset loader's domain, not a file:// path. */
        const val ASSET_BASE = "https://appassets.androidplatform.net/assets/"

        /** Hops and time for shortener resolution. Small on purpose. */
        private const val MAX_SHORTENER_HOPS = 3

        /** How soon after an upgrade a bounce back to http counts as a downgrade. */
        private const val UPGRADE_BOUNCE_WINDOW_MS = 30_000L
        private const val SHORTENER_TIMEOUT_MS = 3000
        private const val SHORTENER_USER_AGENT = "Mozilla/5.0 (Linux; Android) SafeWeb"

        /**
         * Hosts whose whole job is to hide the destination. Only these are resolved before a
         * navigation starts; every other tap is decided from its own address.
         */
        private val SHORTENER_HOSTS = setOf(
            "bit.ly", "bit.do", "tinyurl.com", "tiny.cc", "goo.gl", "ow.ly", "buff.ly",
            "is.gd", "v.gd", "cutt.ly", "shorturl.at", "rebrand.ly", "t.ly", "s.id",
            "t.co", "lnkd.in", "rb.gy", "shorte.st", "x.co", "clck.ru", "u.to",
            "surl.li", "linktr.ee", "tiny.one", "bl.ink", "snip.ly",
        )

    }
    // ---- SafeWeb: the rendered-page rules ------------------------------------------------

    /** The host of the document the WebView is showing, for the subresource and frame rules. */
    /**
     * Whether the page that started this navigation is one the tables open.
     *
     * Used for the documents that carry no address of their own, a top-level data: or blob:
     * URL. The password pass counts as open here: the page was opened on purpose, and the
     * document it made is the same page's own content.
     */
    private fun previousPageAllowed(): Boolean {
        val host = runCatching { Uri.parse(previousUrl).host?.lowercase()?.trimEnd('.') }
            .getOrNull() ?: return false
        val state = DomainPolicy.state(activity)
        val policy = (state as? DomainPolicy.PolicyState.Ready)?.policy ?: return false
        val lock = gate.lock()
        return policy.explicitlyAllowed(host, lock.isAllowed(host)) || lock.hasPass(host)
    }

    private fun pageHost(): String? {
        val url = currentUrl
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        return runCatching { Uri.parse(url).host?.lowercase()?.trimEnd('.') }.getOrNull()
    }

    /**
     * The schemes a browser may follow. Everything else, including intent:, market: and a
     * top-level data: or blob:, is refused: those are how a page hands the phone an app or
     * a document this app never saw.
     */
    private fun refuseScheme(url: String): Boolean {
        val scheme = runCatching { Uri.parse(url).scheme?.lowercase() }.getOrNull() ?: return false
        // javascript: is refused with everything else: he has no use for a bookmarklet in the
        // address bar, and it is the one scheme that runs inside a page the policy already
        // judged. data: and blob: documents are refused here too, and stay available as
        // subresources (an image or a font), which is where real sites use them.
        return when (scheme) {
            "http", "https", "about", "file", "content", "safeweb",
            "mailto", "tel", "sms", "smsto", "mmsto" -> false
            else -> true
        }
    }

    /**
     * The single decision for any URL the app is about to load on his behalf, whether it came
     * from a tap in the page, a long press menu or a tab opened for him. True means the
     * navigation is handled here — refused with the reason on screen, held behind a warning,
     * or already sent on its way by [onProceed] with the address that should actually load
     * (the https form, or a shortener's resolved destination). False means load it as asked.
     *
     * Order matters: the policy gate first, so nothing here can talk its way past a block;
     * then the lookalike warning; then the https upgrade.
     */
    fun refuseNavigation(view: WebView, url: String, onProceed: (String) -> Unit): Boolean {
        val lower = url.lowercase()
        if (lower.startsWith("data:") || lower.startsWith("blob:") || lower.startsWith("javascript:")) {
            val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull()
                ?: url.substringBefore(':')
            showRefusal(view, host, url, NavBlockReason.SCHEME)
            return true
        }
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        val host = HttpsGuard.hostOfUrl(url) ?: return false
        val reason = gate.navigationVerdict(url)
        if (reason != null) {
            showRefusal(view, host, url, reason)
            return true
        }
        // A shortener hides where it goes, and letting it redirect would replace the page
        // before anything could be said about the destination. It is resolved first, against
        // the shortener he tapped and nowhere else, and the destination is then judged by
        // the same gate, the same lookalike check and the same upgrade as a typed address.
        if (host in SHORTENER_HOSTS) {
            resolveShortener(view, url, onProceed)
            return true
        }
        return warnOrUpgrade(view, url, onProceed, onBack = {})
    }

    /**
     * The lookalike warning and the https upgrade for one already gate-cleared address.
     * True when handled here; false when the caller should load [url] exactly as asked.
     */
    private fun warnOrUpgrade(
        view: WebView,
        url: String,
        onProceed: (String) -> Unit,
        onBack: () -> Unit,
    ): Boolean {
        val host = HttpsGuard.hostOfUrl(url) ?: return false
        if (userPreferences.phishingWarningEnabled && host !in phishingApprovedHosts &&
            url !in phishingApprovedOnce
        ) {
            val assessment = PhishingGuard.assess(url)
            if (assessment.warn) {
                showPhishingWarning(view, url, assessment, onBack) { remember ->
                    approvePhishing(url, host, remember)
                    proceedUpgraded(url, onProceed)
                }
                return true
            }
        }
        if (url in httpFallbackOnce) {
            httpFallbackOnce.remove(url)
            return false
        }
        val upgraded = if (userPreferences.preferHTTPSenabled) HttpsGuard.upgrade(url) else null
        if (upgraded == null) return false
        if (url in bouncedHttpUrls) {
            // This address already bounced back from https once. Upgrading it again would
            // loop; asking is the way out of the loop.
            showHttpWarning(view, url, downgrade = true, onBack) {
                httpFallbackOnce.add(url)
                onProceed(url)
            }
            return true
        }
        upgradedFrom[upgraded] = url to System.currentTimeMillis()
        onProceed(upgraded)
        return true
    }

    /** Sends [url] on, upgraded when the switch is on, after a warning was accepted. */
    private fun proceedUpgraded(url: String, onProceed: (String) -> Unit) {
        val upgraded = if (userPreferences.preferHTTPSenabled &&
            url !in bouncedHttpUrls && url !in httpFallbackOnce
        ) HttpsGuard.upgrade(url) else null
        if (upgraded != null) {
            upgradedFrom[upgraded] = url to System.currentTimeMillis()
            // The approval was for the address he saw; carry it to the https form so the
            // backstop does not ask the same question twice.
            if (phishingApprovedOnce.remove(url)) phishingApprovedOnce.add(upgraded)
            onProceed(upgraded)
        } else {
            httpFallbackOnce.remove(url)
            onProceed(url)
        }
    }

    private fun approvePhishing(url: String, host: String, rememberForSession: Boolean) {
        if (rememberForSession) {
            phishingApprovedHosts.add(host)
        } else {
            // One exact address, once. Proceeding is not a whitelist.
            phishingApprovedOnce.add(url)
        }
    }

    /**
     * The backstop in onPageStarted, for navigations refuseNavigation never saw: server
     * redirect chains, forms, script navigations. True when this load was stopped here.
     * The gate's hard block has already run, so a warning here never softens a refusal.
     */
    private fun guardStartedPage(view: WebView, url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        val host = HttpsGuard.hostOfUrl(url) ?: return false
        if (PhishingGuard.isInternalOrLocal(host)) return false

        if (userPreferences.phishingWarningEnabled && host !in phishingApprovedHosts &&
            !phishingApprovedOnce.remove(url)
        ) {
            val assessment = PhishingGuard.assess(url)
            if (assessment.warn) {
                view.stopLoading()
                showPhishingWarning(view, url, assessment, onBack = { goBackOrBlank(view) }) { remember ->
                    approvePhishing(url, host, remember)
                    // The reload upgrades http to https in this same backstop; carry the
                    // approval to that form so he is not asked the same question twice.
                    if (!remember && userPreferences.preferHTTPSenabled) {
                        HttpsGuard.upgrade(url)?.let { phishingApprovedOnce.add(it) }
                    }
                    view.loadUrl(url)
                }
                return true
            }
        }

        if (!lower.startsWith("http://") || !userPreferences.preferHTTPSenabled) return false
        if (httpFallbackOnce.remove(url)) return false
        val upgraded = HttpsGuard.upgrade(url) ?: return false
        val bounced = url in bouncedHttpUrls || upgradedFrom.entries.any { (https, from) ->
            from.first == url && System.currentTimeMillis() - from.second < UPGRADE_BOUNCE_WINDOW_MS &&
                https != url
        }
        view.stopLoading()
        if (bounced) {
            bouncedHttpUrls.add(url)
            showHttpWarning(view, url, downgrade = true, onBack = { goBackOrBlank(view) }) {
                httpFallbackOnce.add(url)
                view.loadUrl(url)
            }
        } else {
            upgradedFrom[upgraded] = url to System.currentTimeMillis()
            view.loadUrl(upgraded)
        }
        return true
    }

    private fun goBackOrBlank(view: WebView) {
        if (view.canGoBack()) view.goBack() else view.loadUrl("about:blank")
    }

    private fun phishingReasonText(reason: PhishingGuard.Reason): String =
        activity.getString(
            when (reason) {
                PhishingGuard.Reason.MIXED_SCRIPT -> R.string.safeweb_phishing_reason_mixed_script
                PhishingGuard.Reason.CONFUSABLE_BRAND -> R.string.safeweb_phishing_reason_confusable
                PhishingGuard.Reason.LOOKALIKE_BRAND -> R.string.safeweb_phishing_reason_lookalike
                PhishingGuard.Reason.BRAND_IN_SUBDOMAIN -> R.string.safeweb_phishing_reason_brand_subdomain
                PhishingGuard.Reason.BRAND_IN_LABEL -> R.string.safeweb_phishing_reason_brand_label
                PhishingGuard.Reason.BRAND_ON_ODD_TLD -> R.string.safeweb_phishing_reason_brand_tld
                PhishingGuard.Reason.SUSPICIOUS_TLD -> R.string.safeweb_phishing_reason_suspicious_tld
                PhishingGuard.Reason.USERINFO_TRICK -> R.string.safeweb_phishing_reason_userinfo
                PhishingGuard.Reason.PUNYCODE -> R.string.safeweb_phishing_reason_punycode
                PhishingGuard.Reason.HIDDEN_DESTINATION -> R.string.safeweb_phishing_reason_hidden
                PhishingGuard.Reason.ODD_SHAPE -> R.string.safeweb_phishing_reason_odd_shape
            }
        )

    /**
     * The lookalike warning. Back is the safe button and the one a stray tap should land
     * on; opening anyway approves this one address once, unless he ticks the box to stop
     * being asked about this site for the rest of the session. Nothing is stored.
     */
    private fun showPhishingWarning(
        view: WebView,
        url: String,
        assessment: PhishingGuard.Assessment,
        onBack: () -> Unit,
        onProceed: (rememberForSession: Boolean) -> Unit,
    ) {
        if (phishingDialogFor == url) return
        phishingDialogFor = url
        val host = HttpsGuard.hostOfUrl(url) ?: url
        val body = StringBuilder()
        if (assessment.brand != null) {
            body.append(
                activity.getString(
                    R.string.safeweb_phishing_body,
                    assessment.displayHost,
                    assessment.brand,
                )
            )
        } else {
            body.append(
                activity.getString(R.string.safeweb_phishing_body_generic, assessment.displayHost)
            )
        }
        if (host != assessment.displayHost) {
            body.append("\n\n").append(activity.getString(R.string.safeweb_phishing_real_host, host))
        }
        for (reason in assessment.reasons) {
            body.append("\n\n• ").append(phishingReasonText(reason))
        }
        val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_ssl_warning, null)
        val dontAskAgain = dialogView.findViewById<CheckBox>(R.id.checkBoxDontAskAgain)
        dontAskAgain.setText(R.string.safeweb_phishing_dont_ask)
        MaterialAlertDialogBuilder(activity).apply {
            setTitle(R.string.safeweb_phishing_title)
            setMessage(body.toString())
            setView(dialogView)
            setCancelable(true)
            setOnCancelListener {
                phishingDialogFor = null
                onBack()
            }
            setOnDismissListener { phishingDialogFor = null }
            setNegativeButton(R.string.action_back) { _, _ -> onBack() }
            setPositiveButton(R.string.safeweb_phishing_proceed) { _, _ ->
                onProceed(dontAskAgain.isChecked)
            }
        }.resizeAndShow()
    }

    /**
     * Plain http after https failed or bounced back. Continuing is his explicit choice,
     * for this one address; with the never-fall-back switch on there is no such button.
     */
    private fun showHttpWarning(
        view: WebView,
        httpUrl: String,
        downgrade: Boolean,
        onBack: () -> Unit,
        onContinueHttp: () -> Unit,
    ) {
        val host = HttpsGuard.hostOfUrl(httpUrl) ?: httpUrl
        MaterialAlertDialogBuilder(activity).apply {
            setTitle(
                if (downgrade) R.string.safeweb_https_downgrade_title
                else R.string.safeweb_https_failed_title
            )
            setMessage(
                activity.getString(
                    if (downgrade) R.string.safeweb_https_downgrade_body
                    else R.string.safeweb_https_failed_body,
                    host,
                )
            )
            setCancelable(true)
            setOnCancelListener { onBack() }
            setNegativeButton(R.string.action_back) { _, _ -> onBack() }
            if (!userPreferences.forceHTTPSenabled) {
                setPositiveButton(R.string.safeweb_https_continue_http) { _, _ -> onContinueHttp() }
            }
        }.resizeAndShow()
    }

    /**
     * One refusal, one surface, drawn where it belongs.
     *
     * A link tapped inside a page is refused in place: the overlay goes over the page he is
     * reading and the tab, the history and the page stay as they were. A refusal with no page
     * to draw over, or a page whose JavaScript is off so nothing can be injected into it, gets
     * the block page in the same tab. Nothing here creates a tab and nothing here navigates on
     * his behalf.
     */
    private fun showRefusal(view: WebView, host: String, url: String, reason: NavBlockReason) {
        // This runs inside a WebView callback on the main thread, where an uncaught throw takes
        // the process down and looks to him like the app closing itself. Everything it touches
        // is therefore guarded, and a failure still ends on the block page.
        runCatching { showRefusalInside(view, host, url, reason) }
            .onFailure { runCatching { showPolicyPage(view, url, reason) } }
    }

    private fun showRefusalInside(view: WebView, host: String, url: String, reason: NavBlockReason) {
        // Anything the tab is showing, including our own start page: replacing the page he was
        // looking at with the block screen is the thing he asked us never to do, and a start page
        // is a page he was looking at. Only a tab with no document at all falls back.
        val current = view.url
        val overPage = view.settings.javaScriptEnabled && !current.isNullOrEmpty()
        if (overPage) {
            view.evaluateJavascript(
                BlockPage.overlayJs(
                    host = host,
                    url = url,
                    reason = reason,
                    hasPassword = gate.lock().hasPassword(),
                    tampered = gate.lock().tampered(),
                    // The card has to offer the same routes the page does, including the wait he
                    // configured: it was defaulting to none, so the only way past was the password.
                    waitDays = if (reason == NavBlockReason.NOT_LISTED) gate.lock().countdownDays() else 0,
                ),
                null,
            )
        } else {
            showPolicyPage(view, url, reason)
        }
    }

    /**
     * One HEAD, one byte if the HEAD is refused, three hops, three seconds a hop. The
     * destination is judged before anything loads: gate, lookalike warning, https upgrade,
     * and the resolved address is the one that opens, so a second, different redirect
     * cannot swap it afterwards. A destination that cannot be read is asked about instead
     * of being followed blind.
     */
    private fun resolveShortener(view: WebView, url: String, onProceed: (String) -> Unit) {
        resolver.execute {
            val target = resolveOnThread(url)
            activity.runOnUiThread {
                if (target == null) {
                    if (userPreferences.phishingWarningEnabled) {
                        val host = HttpsGuard.hostOfUrl(url) ?: url
                        showPhishingWarning(
                            view,
                            url,
                            PhishingGuard.Assessment(
                                PhishingGuard.WARN_THRESHOLD,
                                listOf(PhishingGuard.Reason.HIDDEN_DESTINATION),
                                host,
                                null,
                            ),
                            onBack = {},
                        ) { remember ->
                            approvePhishing(url, host, remember)
                            proceedUpgraded(url, onProceed)
                        }
                    } else {
                        proceedUpgraded(url, onProceed)
                    }
                    return@runOnUiThread
                }
                val reason = gate.navigationVerdict(target)
                if (reason != null) {
                    val targetHost = HttpsGuard.hostOfUrl(target) ?: target
                    showRefusal(view, targetHost, target, reason)
                    return@runOnUiThread
                }
                if (!warnOrUpgrade(view, target, onProceed, onBack = {})) {
                    onProceed(target)
                }
            }
        }
    }

    private fun resolveOnThread(url: String): String? {
        return try {
            var current = url
            var hops = 0
            while (hops < MAX_SHORTENER_HOPS) {
                val (code, location) = headOrRange(current)
                if (code in 300..399 && !location.isNullOrEmpty()) {
                    current = java.net.URL(java.net.URL(current), location).toString()
                    hops++
                    continue
                }
                break
            }
            if (current == url) null else current
        } catch (e: Exception) {
            null
        }
    }

    private fun headOrRange(url: String): Pair<Int, String?> {
        val head = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = SHORTENER_TIMEOUT_MS
            readTimeout = SHORTENER_TIMEOUT_MS
            requestMethod = "HEAD"
            setRequestProperty("User-Agent", SHORTENER_USER_AGENT)
        }
        val code = try { head.responseCode } catch (e: Exception) { -1 }
        val location = head.getHeaderField("Location")
        head.disconnect()
        if (code in 300..399 && !location.isNullOrEmpty()) return code to location
        if (code != -1 && code != 405 && code != 501) return code to location
        // HEAD refused: ask for the first byte only, the smallest GET there is.
        val get = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = SHORTENER_TIMEOUT_MS
            readTimeout = SHORTENER_TIMEOUT_MS
            setRequestProperty("Range", "bytes=0-0")
            setRequestProperty("User-Agent", SHORTENER_USER_AGENT)
        }
        return try {
            get.responseCode to get.getHeaderField("Location")
        } catch (e: Exception) {
            -1 to null
        } finally {
            get.disconnect()
        }
    }

    /**
     * Reads the page as it renders and applies the shape rules: a page with almost no text
     * of its own that pulls code or frames from a host nobody vetted, or that paints its
     * content as pictures instead of writing it. Both close the page.
     *
     * This runs again, up to [PageInspector.MAX_RECHECKS] times, when the page asks through
     * the bridge: content injected after load is otherwise never seen.
     */
    private fun inspectPage(view: WebView, url: String) {
        // about:blank is inspected too: a window opened on it inherits the opener's
        // origin, so the opener can write a whole page into the new tab while the
        // address bar keeps saying about:blank. An empty one is just a new tab and
        // stays; one with content in it is judged like any other page.
        val blank = url == "about:blank"
        if (!blank && !url.startsWith("http://") && !url.startsWith("https://")) return
        if (!url.startsWith("http://") && !url.startsWith("https://")) return
        if (!view.settings.javaScriptEnabled) return
        ensureBridge(view)
        val startedAt = android.os.SystemClock.elapsedRealtime()
        view.evaluateJavascript(PageInspector.script()) { raw ->
            InspectionCost.record(android.os.SystemClock.elapsedRealtime() - startedAt)
            if (url != currentUrl && url != view.url) return@evaluateJavascript
            val verdict = PageInspector.parse(url, raw)
            if (verdict.empty) {
                // The write into a blank tab comes after it loads, so the watcher
                // goes in even when there is nothing to judge yet. A document.write
                // replaces the document the watcher was attached to, so a blank tab
                // is also looked at again a few times on a timer, inside the same
                // re-check budget a page that changes constantly gets.
                if (blank) {
                    view.evaluateJavascript(PageInspector.watchScript(), null)
                    if (recheckCount < PageInspector.MAX_RECHECKS) {
                        recheckCount++
                        decisionHandler.postDelayed({
                            if (view.url == "about:blank") inspectPage(view, "about:blank")
                        }, 2_000L)
                    }
                }
                return@evaluateJavascript
            }
            if (verdict.empty) return@evaluateJavascript
            val state = DomainPolicy.state(activity)
            if (state is DomainPolicy.PolicyState.Ready) {
                val policy = state.policy
                val host = pageHost()
                val pageAllowed = host != null && policy.explicitlyAllowed(host, gate.lock().isAllowed(host))
                // For the two rules that must never yield to a stored allow, the question is
                // what the tables say, not what he or the detector once decided: a host that
                // forges its way onto the allowlist still cannot serve a page out of a bucket
                // or define a proxy library's globals.
                val tablesAllow = host != null && policy.explicitlyAllowed(host)
                // A popup opened on about:blank is where OAuth and payment windows write their
                // own small page: almost no text, a script from each of their own CDNs. That is
                // exactly the shell's shape, so the shape rules are not asked about a document
                // that has no address of its own. The rules a proxy cannot avoid, its globals
                // and a frame hidden inside an opaque one, are asked below either way.
                val reason = if (blank) null else PageInspector.shellReason(verdict, host, pageAllowed) { h ->
                val reason = PageInspector.shellReason(verdict, host, pageAllowed) { h ->
                    policy.explicitlyAllowed(h, gate.lock().isAllowed(h))
                }
                if (reason != null) {
                    showPolicyPage(view, url, reason)
                    return@evaluateJavascript
                }
                // The cloaking frame: about:blank, srcdoc, data: or blob: stretched
                // over the screen, or hiding a frame to a host nobody vetted. The
                // gate never sees those documents (they make no http request), so
                // this is the only place they can be judged. On a blank tab the
                // page is not allowed by definition, so a fullscreen opaque frame
                // written into it closes it.
                // A blank tab makes no claim in an address bar, so the fullscreen test does not
                // apply to it; a frame hidden inside an opaque one does, on any page.
                val opaque = PageInspector.opaqueFrameReason(verdict, host, blank || pageAllowed) { h ->
                    policy.explicitlyAllowed(h, gate.lock().isAllowed(h))
                }
                if (opaque != null) {
                    showPolicyPage(view, url, opaque)
                    return@evaluateJavascript
                }
                // A page served out of a bucket is a page nobody vetted: the proxy in his
                // corpus was a static site in S3. The decision is on what actually arrived,
                // not on the address, so an asset or a download from the same bucket is
                // untouched and only a web page is closed. A page the tables allow is never
                // closed here, and the hard classes were asked long before this point.
                if (!tablesAllow && verdict.html && host != null &&
                    ObjectStorageRule.hit(host) != null
                ) {
                    showPolicyPage(view, url, NavBlockReason.OBJECT_STORAGE)
                    return@evaluateJavascript
                }
                // The rule that survives a rename: the page defined a proxy library's own
                // global, whatever its files are called. It does not yield to the tables any
                // more: a single-file proxy served from an allowlisted CDN needs no stock path
                // for a URL rule to see, and the globals are the only thing left that names it.
                // The cost is close to zero because no ordinary page defines any of these
                // names, which is why this one rule is allowed to outrank an allowance.
                if (verdict.proxyGlobal.isNotEmpty()) {
                    showPolicyPage(view, url, NavBlockReason.PROXY)
                    return@evaluateJavascript
                }
                // A page wearing another trusted site's name, and the shell's own navigation.
                // Neither yields to the allowlist: an allowlisted host serving a proxy shell is
                // exactly what they were built for, and the first fetch is already spent.
                if (host != null &&
                    PageInspector.brandTitleReason(verdict, host) { h -> policy.explicitlyAllowed(h) } != null
                ) {
                    showPolicyPage(view, url, NavBlockReason.PROXY)
                    return@evaluateJavascript
                }
                if (PageInspector.partnersExtrasReason(verdict) != null) {
                    showPolicyPage(view, url, NavBlockReason.PROXY)
                    return@evaluateJavascript
                }
            }
            // Late content is the common case on a page that loads itself in pieces, so the
            // watcher goes in after the first clean look.
            // A provisional page is never revealed on the strength of being clean. Until a rule
            // says this is a kind of site that opens, it stays closed, exactly as it was before
            // the cover existed. The kind rule is what turns this line into a reveal.
            val decidedHost = runCatching { Uri.parse(url).host }.getOrNull()
                ?.lowercase()?.trimEnd('.')
            if (gate.isProvisional(decidedHost)) {
                gate.endProvisional(decidedHost)
                // The one case default deny leaves open: a hospital, a school or a government
                // body on a domain nobody knows. Two independent signals are required, the
                // page has already survived the shape, globals and object-storage rules, and
                // the verdict is written down where he can see it and remove it.
                // Only the host being under a vetted namespace opens a page by itself. The kind
                // a page declares about itself is content it controls: a hint for the UI, never a
                // way past the gate.
                if (decidedHost != null && SiteKindRule.hostIsVetted(decidedHost)) {
                    // For this session only: the app does not get to widen his allow list.
                    gate.lock().revealForThisSession(decidedHost)
                    hideDecisionCover()
                    return@evaluateJavascript
                }
                // The name-admitted families, on the same cover and the same test: the page has
                // already survived the shape, globals and object-storage rules by the time this
                // line runs, so a clean exam-prep site is revealed and a deployment that names
                // itself `school` but defines a proxy global was closed above.
                if (decidedHost != null && NameAdmitRule.hit(decidedHost) != null) {
                    gate.lock().revealForThisSession(decidedHost)
                    hideDecisionCover()
                    return@evaluateJavascript
                }
                showPolicyPage(view, url, NavBlockReason.NOT_LISTED)
                return@evaluateJavascript
            }
            gate.endProvisional(decidedHost)
            hideDecisionCover()
            view.evaluateJavascript(PageInspector.watchScript(), null)
        }
    }

    /**
     * The cover over a page that is only loading so the inspector can judge it. A site on no
     * list is never shown while it is being decided: a plain state in the app's own colours
     * covers the WebView, the page loads underneath, and it is revealed only on a pass. On a
     * fail the document is replaced by the block page and the cover goes away with it.
     */
    private var decisionCover: android.view.View? = null
    private var decisionToken: Runnable? = null
    private val decisionHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** Eight seconds, counted from the navigation, not from the load event. */
    private val decisionTimeoutMs = 8_000L

    private fun showDecisionCover(view: WebView) {
        if (decisionCover != null) return
        val parent = view.parent as? android.view.ViewGroup ?: return
        val cover = android.widget.FrameLayout(activity).apply {
            setBackgroundColor(0xFF101010.toInt())
            isClickable = true
            isFocusable = true
            addView(
                android.widget.TextView(activity).apply {
                    text = activity.getString(R.string.safeweb_checking)
                    setTextColor(0xFFEDEDED.toInt())
                    textSize = 16f
                    gravity = android.view.Gravity.CENTER
                },
                android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        parent.addView(
            cover,
            android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        decisionCover = cover
    }

    private fun hideDecisionCover() {
        decisionToken?.let { decisionHandler.removeCallbacks(it) }
        decisionToken = null
        decisionCover?.let { cover ->
            (cover.parent as? android.view.ViewGroup)?.removeView(cover)
        }
        decisionCover = null
    }

    private fun showPolicyPage(
        view: WebView,
        url: String,
        reason: NavBlockReason,
        baseUrl: String? = null,
    ) {
        hideDecisionCover()
        // A data: or blob: address carries the document itself, so only its scheme
        // is ever shown or written into the block page.
        val shownUrl = if (url.startsWith("data:", true) || url.startsWith("blob:", true)) {
            url.substringBefore(':').lowercase() + ":"
        } else {
            url
        }
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: shownUrl
        val host = runCatching { Uri.parse(url).host?.lowercase() }.getOrNull() ?: url
        val page = BlockPage.html(
            host = host,
            url = shownUrl,
            url = url,
            reason = reason,
            countdownMs = 0L,
            hasPassword = gate.lock().hasPassword(),
            tampered = gate.lock().tampered(),
            // The routes the page offers have to match what is set up: the period he configured,
            // and the date it opens.
            waitDays = if (reason == NavBlockReason.NOT_LISTED) gate.lock().countdownDays() else 0,
        )
        // Posted, because this is called from inside the override that is refusing the
        // navigation, and a load started there is not reliably applied.
        view.post {
            view.loadDataWithBaseURL(baseUrl ?: url, page, "text/html", "utf-8", null)
        }
    }

    /**
     * The bridge the in-page guards ask: may this host be reached, and please look again.
     * It is added once per WebView and carries no way to unlock anything.
     */
    private fun ensureBridge(view: WebView) {
        installBridge(view)
        // Every new document gets a fresh script context, so the guard goes in every time.
        view.evaluateJavascript(PageInspector.networkGuardScript(), null)
    }

    private fun installBridge(view: WebView) {
        inspectedView = view
        if (!bridgeInstalled) {
            view.addJavascriptInterface(
                SafeWebBridge(
                    isHostAllowed = { host -> gate.isHostAllowed(host) },
                    onRecheck = {
                        val target = inspectedView
                        val now = System.currentTimeMillis()
                        if (target != null &&
                            recheckCount < PageInspector.MAX_RECHECKS &&
                            now - lastRecheckAt >= PageInspector.RECHECK_MIN_INTERVAL_MS
                        ) {
                            recheckCount++
                            lastRecheckAt = now
                            activity.runOnUiThread { inspectPage(target, target.url ?: "") }
                        }
                    },
                    onSpeculate = { href, rel, download, target ->
                        val tab = inspectedView
                        if (tab != null) {
                            activity.runOnUiThread {
                                runCatching {
                                    com.safeweb.browser.speed.Speculation.consider(
                                        tab, activity, userPreferences, gate,
                                        incognito = smartCookieView.isIncognito,
                                        url = href,
                                        currentUrl = tab.url,
                                        hints = com.safeweb.browser.speed.LinkHints(
                                            rel = rel, download = download, target = target,
                                        ),
                                    )
                                }
                            }
                        }
                    },
                    onAllowImages = {
                        // He tapped one deferred picture. The lift is honoured only right
                        // after a real touch on the page: the bridge is reachable from any
                        // page script, and a page that could call this in its own code would
                        // load every image it deferred — exactly the data saver's saving.
                        // The other pictures still carry no src, so they stay deferred, and
                        // nothing happens if he blocked images himself.
                        activity.runOnUiThread {
                            runCatching { smartCookieView.allowImagesFromPage() }
                        }
                    },
                ),
                "SafeWeb",
            )
            bridgeInstalled = true
        }
    }

    /**
     * Hover/touch warming and media discipline for the page that just finished. Not on
     * a block page: there is nothing there to warm, and its own links are safeweb://
     * commands, not navigation. The scripts are idempotent, so a page that finishes
     * twice is not hooked twice.
     */
    private fun installSpeedHooks(view: WebView, url: String) {
        if (!view.settings.javaScriptEnabled) return
        if (gate.hardBlockPage(url) != null) return
        runCatching {
            installBridge(view)
            if (!smartCookieView.isIncognito &&
                (userPreferences.preconnectEnabled || userPreferences.prefetchEnabled)
            ) {
                view.evaluateJavascript(
                    com.safeweb.browser.speed.Speculation.hoverScript(), null
                )
            }
            view.evaluateJavascript(
                com.safeweb.browser.speed.Speculation.mediaScript(
                    dataSaver = dataSaverActive,
                    tapLabel = activity.getString(R.string.safeweb_data_saver_tap_image),
                ),
                null,
            )
        }
    }

    /**
     * How many requests this page made were refused, in the address field. A page that
     * looks broken because its scripts were stopped says so instead of just sitting there.
     */
    private fun showBlockedCount() {
        val badge = activity.findViewById<android.widget.TextView>(R.id.search_blocked_count)
                ?: return
        val count = gate.blockedCount()
        badge.visibility = if (count > 0) android.view.View.VISIBLE else android.view.View.GONE
        badge.text = count.toString()
    }

    private var bridgeInstalled = false
    private val resolver = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Serves the block page's own assets (the bundled IBM Plex Sans Arabic) under
     * https://appassets.androidplatform.net/assets/, which is the only base URL a WebView
     * accepts for local files without weakening file access.
     */
    private val assetLoader: androidx.webkit.WebViewAssetLoader by lazy {
        androidx.webkit.WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", androidx.webkit.WebViewAssetLoader.AssetsPathHandler(activity))
            .build()
    }
    private var inspectedView: WebView? = null
    private var recheckCount = 0
    private var lastRecheckAt = 0L
}
