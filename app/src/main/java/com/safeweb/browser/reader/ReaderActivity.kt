package com.safeweb.browser.reader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import com.cookiegames.smartcookie.IncognitoActivity
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.preference.UserPreferences
import java.io.File
import javax.inject.Inject

/**
 * The reader screen: the extracted article, nothing else.
 *
 * It is its own activity with its own WebView and JavaScript off, which is what makes the
 * promises cheap to keep. The page underneath is never navigated, scrolled or reloaded, so
 * leaving reader mode returns to it exactly as it was. The article document is
 * self-contained, so it reads offline once extracted; images load lazily behind the text.
 * A link tapped here goes back through the browser as an ordinary navigation, policy and
 * all, in a new tab (or an incognito tab, when the article came from one).
 */
class ReaderActivity : Activity() {

    @Inject lateinit var userPreferences: UserPreferences

    private lateinit var webView: WebView
    private lateinit var themeButton: Button
    private var article: ReaderExtractor.Article? = null
    private var theme: ReaderExtractor.Theme = ReaderExtractor.Theme.LIGHT
    private var fontIndex: Int = ReaderExtractor.DEFAULT_FONT_INDEX
    private var incognito: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        injector.inject(this)

        incognito = intent.getBooleanExtra(EXTRA_INCOGNITO, false)
        theme = ReaderExtractor.Theme.fromId(userPreferences.readerTheme)
        fontIndex = userPreferences.readingTextSize
            .coerceIn(0, ReaderExtractor.FONT_SIZES_PX.lastIndex)

        val path = intent.getStringExtra(EXTRA_ARTICLE_FILE)
        article = path?.let {
            runCatching { ReaderExtractor.Article.fromJson(File(it).readText()) }.getOrNull()
        }
        if (article == null) {
            finish()
            return
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#202124"))
            setPadding(8, 8, 8, 8)
        }
        fun barButton(text: String, description: Int, onClick: () -> Unit) = Button(this).apply {
            this.text = text
            contentDescription = getString(description)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }
        bar.addView(barButton("✕", R.string.safeweb_reader_exit) { finish() })
        bar.addView(LinearLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        bar.addView(barButton("A−", R.string.safeweb_reader_smaller) {
            if (fontIndex > 0) {
                fontIndex--
                userPreferences.readingTextSize = fontIndex
                render(keepScroll = true)
            }
        })
        bar.addView(barButton("A+", R.string.safeweb_reader_bigger) {
            if (fontIndex < ReaderExtractor.FONT_SIZES_PX.lastIndex) {
                fontIndex++
                userPreferences.readingTextSize = fontIndex
                render(keepScroll = true)
            }
        })
        themeButton = barButton("", R.string.safeweb_reader_theme) {
            theme = theme.next()
            userPreferences.readerTheme = theme.id
            render(keepScroll = true)
        }
        bar.addView(themeButton)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = false
            settings.domStorageEnabled = false
            settings.loadsImagesAutomatically = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val url = request.url
                    if (url.scheme == "http" || url.scheme == "https") {
                        openInBrowser(url)
                    }
                    // Anything else (javascript:, data:, intent:, file:) goes nowhere:
                    // the reader page has no business launching it.
                    return true
                }
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }

        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar)
            addView(webView)
        })
        render(keepScroll = false)
    }

    private fun render(keepScroll: Boolean) {
        val current = article ?: return
        themeButton.text = getString(
            when (theme) {
                ReaderExtractor.Theme.LIGHT -> R.string.safeweb_reader_theme_light
                ReaderExtractor.Theme.DARK -> R.string.safeweb_reader_theme_dark
                ReaderExtractor.Theme.SEPIA -> R.string.safeweb_reader_theme_sepia
            }
        )
        val scrollY = if (keepScroll) webView.scrollY else 0
        webView.loadDataWithBaseURL(
            current.sourceUrl,
            ReaderExtractor.renderHtml(current, theme, fontIndex),
            "text/html",
            "utf-8",
            null
        )
        if (scrollY > 0) {
            webView.postDelayed({ webView.scrollTo(0, scrollY) }, 120)
        }
    }

    private fun openInBrowser(url: Uri) {
        val intent = if (incognito) {
            IncognitoActivity.createIntent(this, url)
        } else {
            Intent(Intent.ACTION_VIEW, url).setPackage(packageName)
        }
        runCatching { startActivity(intent) }
        finish()
    }

    override fun onDestroy() {
        // An incognito article leaves nothing behind in the cache.
        if (incognito) {
            intent.getStringExtra(EXTRA_ARTICLE_FILE)?.let { runCatching { File(it).delete() } }
        }
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ARTICLE_FILE = "reader_article_file"
        private const val EXTRA_INCOGNITO = "reader_incognito"

        fun intent(context: Context, articleFile: File, incognito: Boolean): Intent =
            Intent(context, ReaderActivity::class.java)
                .putExtra(EXTRA_ARTICLE_FILE, articleFile.absolutePath)
                .putExtra(EXTRA_INCOGNITO, incognito)
    }
}
