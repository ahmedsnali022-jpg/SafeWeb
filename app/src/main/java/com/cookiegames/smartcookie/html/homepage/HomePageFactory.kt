package com.cookiegames.smartcookie.html.homepage

import android.app.Application
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import android.webkit.URLUtil
import com.cookiegames.smartcookie.AppTheme
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.browser.HomepageTypeChoice
import com.cookiegames.smartcookie.constant.FILE
import com.cookiegames.smartcookie.constant.UTF8
import com.cookiegames.smartcookie.database.history.HistoryRepository
import com.cookiegames.smartcookie.html.HtmlPageFactory
import com.cookiegames.smartcookie.html.ListPageReader
import com.cookiegames.smartcookie.html.jsoup.*
import com.cookiegames.smartcookie.preference.UserPreferences
import com.cookiegames.smartcookie.search.SearchEngineProvider
import com.cookiegames.smartcookie.utils.DrawableUtils
import dagger.Reusable
import io.reactivex.Single
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileWriter
import java.net.URI
import javax.inject.Inject


/**
 * A factory for the home page.
 */
@Reusable
class HomePageFactory @Inject constructor(
        private val application: Application,
        private val searchEngineProvider: SearchEngineProvider,
        private val homePageReader: HomePageReader,
        private var userPreferences: UserPreferences,
        private var resources: Resources,
        private val historyRepository: HistoryRepository,
        private val listPageReader: ListPageReader
) : HtmlPageFactory {

    private val title = application.getString(R.string.home)

    override fun buildPage(): Single<String> = Single
        .just(searchEngineProvider.provideSearchEngine())
        .map { (iconUrl, queryUrl, _) ->
            parse(homePageReader.provideHtml(application)) andBuild {
                title { title }
                charset { UTF8 }
                // Arabic reads right to left, so the start page lays out that way too.
                tag("html") {
                    attr("dir", if (java.util.Locale.getDefault().language == "ar") "rtl" else "ltr")
                    attr("lang", java.util.Locale.getDefault().language)
                }
                body {
                    // Add background image
                    if(userPreferences.imageUrlString != ""){ tag("body") { attr("style", "background: url('" + userPreferences.imageUrlString + "') center/cover no-repeat fixed;") } }

                    // The engine mark is its own element at the start of the row, so the field
                    // no longer needs a background image and a padding guess to clear it.
                    id("search_engine_icon") { attr("src", iconUrl) }

                    // Fill params in scripts
                    tag("script") {
                        html(
                                if(userPreferences.homepageType == HomepageTypeChoice.INFORMATIVE){
                                    html()
                                            .replace("\${ENDPOINT}", userPreferences.newsEndpoint)
                                            .replace("\${BASE_URL}", queryUrl)
                                            .replace("&", "\\u0026")
                                }
                                else{
                                    html()
                                            .replace("\${BASE_URL}", queryUrl)
                                            .replace("&", "\\u0026")
                                }
                        )
                    }

                    if(userPreferences.homepageType == HomepageTypeChoice.FOCUSED){
                        id("image_url").remove()
                    }

                    // Shortcuts
                    if(userPreferences.showShortcuts){
                        val shortcuts = arrayListOf(userPreferences.link1, userPreferences.link2, userPreferences.link3, userPreferences.link4)

                        id("edit_shortcuts"){ text(resources.getString(R.string.edit_shortcuts)) }
                        id("apply"){ text(resources.getString(R.string.apply)) }
                        id("link1click"){ attr("href", shortcuts[0])}
                        id("link2click"){ attr("href", shortcuts[1])}
                        id("link3click"){ attr("href", shortcuts[2])}
                        id("link4click"){ attr("href", shortcuts[3])}

                        shortcuts.forEachIndexed { index, element ->
                            // The label carries the meaning even before a favicon loads.
                            id("link" + (index + 1) + "label") { text(shortcutLabel(element)) }
                            if(!URLUtil.isValidUrl(element)){
                                val icon = createIconByName('?')
                                val encoded = bitmapToBase64(icon)

                                id("link" + (index + 1)){ attr("src",
                                        "data:image/png;base64,$encoded"
                                )}

                                return@forEachIndexed
                            }

                            val url = URI(element.replaceFirst("www.", ""))
                            val icon = createIconByName(url.host.first().uppercaseChar())
                            val encoded = bitmapToBase64(icon)
                            id("link" + (index + 1)){ attr("src", "https://${URI(element).host}/favicon.ico")}
                            id("link" + (index + 1)){ attr("onerror", "this.src = 'data:image/png;base64,$encoded';")}

                        }

                        id("search_input"){ attr("placeholder", resources.getString(R.string.search_homepage))}
                    }
                    else{
                        id("shortcuts"){ attr("style", "display: none;")}
                    }

                }
            }
        }
        .map { content -> Pair(createHomePage(), if (userPreferences.startPageBlank) blankPage() else content) }
        .doOnSuccess { (page, content) ->
            FileWriter(page, false).use {
                if(userPreferences.startPageThemeEnabled && userPreferences.useTheme == AppTheme.LIGHT){
                    it.write(content)
                }
                else if(userPreferences.startPageThemeEnabled && userPreferences.useTheme == AppTheme.BLACK){
                    it.write(content + "<style>body {\n" +
                            "    background-color: #000000;\n" +
                            "} .text, .edit{" +
                            "color: #ffffff;" +
                            "fill: #ffffff;" +
                            "}</style>")
                }
                else if(userPreferences.startPageThemeEnabled && userPreferences.useTheme == AppTheme.DARK){
                    it.write(content + "<style>body {\n" +
                            "    background-color: #2a2a2a;\n" +
                            "} .text, .edit{" +
                            "color: #ffffff;" +
                            "fill: #ffffff;" +
                            "}</style>")
                }
                else{
                    it.write(content)
                }
            }
        }
        .map { (page, _) -> "$FILE$page" }

    /**
     * A start page with nothing on it: still our own file, never a third-party page, so the
     * gate has nothing to inspect and nothing can load that we did not write.
     */
    private fun blankPage(): String {
        val background = if (userPreferences.imageUrlString.isEmpty()) "" else
            "body{background:url('" + userPreferences.imageUrlString + "') center/cover no-repeat fixed;}"
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">" +
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">" +
                "<title></title><style>html,body{margin:0;height:100%;background:#fcfaf6;}" +
                "@media (prefers-color-scheme: dark){html,body{background:#121311;}}" +
                background + "</style></head><body></body></html>"
    }

    /**
     * Create the home page file.
     */
    fun createHomePage() = File(application.filesDir, FILENAME)

    /** A short name for a shortcut tile: the host without www, or the text itself if it is not a URL. */
    private fun shortcutLabel(element: String): String {
        if (!URLUtil.isValidUrl(element)) return element.take(14)
        return try {
            URI(element).host?.removePrefix("www.")?.take(20) ?: element.take(14)
        } catch (e: Exception) {
            element.take(14)
        }
    }

    fun createIconByName(name: Char): Bitmap{
        val icon = DrawableUtils.createRoundedLetterImage(
                name,
                64,
                64,
                Color.GRAY
        )
        return icon
    }

    fun bitmapToBase64(bitmap: Bitmap): String{
        val byteArrayOutputStream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, byteArrayOutputStream)
        val byteArray: ByteArray = byteArrayOutputStream.toByteArray()
        val encoded: String = Base64.encodeToString(byteArray, Base64.NO_WRAP)
        return encoded
    }

    companion object {

        const val FILENAME = "homepage.html"

    }

}
