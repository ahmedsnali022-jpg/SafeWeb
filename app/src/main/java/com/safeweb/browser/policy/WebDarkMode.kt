package com.safeweb.browser.policy

import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import java.util.Collections
import java.util.WeakHashMap

/**
 * Dark on web content, with the platform's own mechanism.
 *
 * Two APIs, and the newer one is the right one: algorithmic darkening only darkens a page that
 * does not already offer a dark theme, so a site that ships its own dark colours is left alone.
 * The old force-dark call paints everything dark and ignores the site, which is why it is the
 * fallback rather than the first choice. Which one a phone gets depends on its WebView version,
 * not on the Android version: both are feature-checked at runtime.
 *
 * What it does to a page, honestly: it re-colours text, backgrounds and form controls, and it
 * inverts nothing. Images are left as they are, which is why a photo of a dark scene on a page
 * that was white can look odd against the new background, and why some sites with hard-coded
 * colours end up with unreadable grey text. That is the reason for the switch, and the reason
 * the block page declares its own colour scheme: a page that says `color-scheme: dark` is never
 * darkened, so the block page and the checking cover keep the styling they were written with.
 */
object WebDarkMode {

    /** Every WebView this process has created, weakly, so a toggle reaches open pages. */
    private val open = Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

    /** True when the phone's WebView can darken a page itself, without our CSS. */
    fun platformHandlesIt(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) ||
            WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)

    /** Applied at creation and again on every toggle. */
    fun apply(webView: WebView, on: Boolean) {
        open.add(webView)
        val settings = webView.settings
        when {
            WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING) ->
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, on)

            WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK) ->
                WebSettingsCompat.setForceDark(
                    settings,
                    if (on) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF,
                )
        }
    }

    /**
     * A toggle that only took effect on the next page would look broken, so every open page is
     * re-coloured now. A reload is what makes the page repaint with the new setting; scroll
     * position is lost, which is the price of seeing the change at once.
     */
    fun applyToOpenPages(on: Boolean) {
        for (view in open.toList()) {
            apply(view, on)
            runCatching { view.reload() }
        }
    }
}
