/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 * Created by CookieJarApps 7/11/2020 */

package com.cookiegames.smartcookie.popup

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.webkit.CookieManager
import android.widget.*
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import com.cookiegames.smartcookie.AppTheme
import com.cookiegames.smartcookie.IncognitoActivity
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.adblock.allowlist.AllowListModel
import com.cookiegames.smartcookie.browser.JavaScriptChoice
import com.cookiegames.smartcookie.browser.MenuDividerClass
import com.cookiegames.smartcookie.browser.MenuItemClass
import com.cookiegames.smartcookie.browser.TabsManager
import com.cookiegames.smartcookie.browser.activity.BrowserActivity
import com.cookiegames.smartcookie.controller.UIController
import com.cookiegames.smartcookie.database.Bookmark
import com.cookiegames.smartcookie.database.HistoryEntry
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.dialog.BrowserDialog
import com.cookiegames.smartcookie.dialog.DialogItem
import com.cookiegames.smartcookie.download.DownloadActivity
import com.cookiegames.smartcookie.extensions.color
import com.cookiegames.smartcookie.extensions.copyToClipboard
import com.cookiegames.smartcookie.extensions.drawable
import com.cookiegames.smartcookie.extensions.snackbar
import com.cookiegames.smartcookie.history.HistoryActivity
import com.cookiegames.smartcookie.preference.UserPreferences
import com.safeweb.browser.policy.LockState
import com.safeweb.browser.policy.UserBlockList
import com.cookiegames.smartcookie.settings.activity.SettingsActivity
import com.cookiegames.smartcookie.utils.IntentUtils
import com.cookiegames.smartcookie.utils.Utils
import com.cookiegames.smartcookie.utils.isSpecialUrl
import com.cookiegames.smartcookie.utils.stringContainsItemFromList
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.net.URL
import javax.inject.Inject
import kotlin.math.roundToInt


class PopUpClass {
    private var list: ListView? = null
    private var uiController: UIController? = null

    @Inject
    lateinit var userPreferences: UserPreferences

    @Inject
    lateinit var tabsManager: TabsManager

    @Inject
    lateinit var allowListModel: AllowListModel

    /**
     * "Block this site": the exact host he is looking at goes on his own block list. That list
     * is shown nowhere and has no way to take an entry back, which is what he asked for: the
     * block stays, the site does not. Not behind the password: it closes a site rather than
     * opening one. The confirmation says what it will do before it does it.
     */
    private fun blockCurrentSite(activity: BrowserActivity, url: String?, done: () -> Unit) {
        if (url.isNullOrBlank() || url.isSpecialUrl()) return
        val host = try {
            Uri.parse(url).host?.lowercase()?.trimEnd('.')
        } catch (e: Exception) {
            null
        }
        if (host.isNullOrEmpty()) return
        MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.safeweb_menu_block_site))
                .setMessage(activity.getString(R.string.safeweb_menu_block_message, host))
                .setPositiveButton(activity.getString(R.string.safeweb_menu_block_confirm)) { _, _ ->
                    // No password. Blocking a page he is looking at only ever closes it, and a
                    // password belongs on the actions that open something, not on the ones that
                    // close it. The confirmation above is the only step, and it names the host.
                    UserBlockList.get(activity).add(url)
                    activity.snackbar(
                        activity.getString(R.string.safeweb_menu_block_done, host)
                    )
                    done()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    //PopupWindow display method
    fun showPopupWindow(view: View, activity: BrowserActivity) {
        view.context.injector.inject(this)

        val inflater = view.context.getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
        val popupView: View?

        if(userPreferences.bottomBar) popupView = inflater.inflate(R.layout.toolbar_menu_btm, null)
        else popupView = inflater.inflate(R.layout.toolbar_menu, null)
        
        val r = view.context.resources

        val px = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, 228f, r.displayMetrics).roundToInt()

        val focusable = true
        uiController = view.context as UIController

        val popupWindow = PopupWindow(popupView, px, LinearLayout.LayoutParams.WRAP_CONTENT, focusable)
        popupWindow.isOutsideTouchable = true
        popupWindow.isFocusable = true
        popupWindow.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        var relView = popupView.findViewById<RelativeLayout>(R.id.toolbar_menu)

        // SafeWeb: the menu gets an explicit surface + on-surface pair. It must not inherit the
        // app theme's text colour, and it must not guess the surface from userPreferences.useTheme:
        // the activity's real theme can be dark (follow system) while that preference is still LIGHT,
        // which is what left white text on a white panel. Both the panel and the text/icon colour
        // now come from the same effective theme, so they cannot disagree.
        val effectiveTheme = activity.effectiveTheme()
        val darkMenu = activity.isIncognito() || effectiveTheme != AppTheme.LIGHT
        val panelRes = when {
            activity.isIncognito() -> R.drawable.toolbar_dark
            effectiveTheme == AppTheme.DARK -> R.drawable.toolbar_dark
            effectiveTheme == AppTheme.BLACK -> R.drawable.toolbar_black
            else -> R.drawable.toolbar
        }
        popupView.findViewById<ConstraintLayout>(R.id.transparent_container).setBackgroundResource(panelRes)
        // The icon buttons are circles on the same panel: one wash for the whole popup.
        val circleRes = if (darkMenu) R.drawable.ripple_circle_dark else R.drawable.ripple_circle_light
        for (id in intArrayOf(R.id.back_option, R.id.forward_option, R.id.open_in_app,
                        R.id.bookmark_option, R.id.close_option)) {
            popupView.findViewById<View>(id)?.setBackgroundResource(circleRes)
        }
        val panelColor = ContextCompat.getColor(view.context, when {
            activity.isIncognito() || effectiveTheme == AppTheme.DARK -> R.color.gray_dark
            effectiveTheme == AppTheme.BLACK -> R.color.black
            else -> R.color.white
        })

        val currentView = activity.tabsManager.currentTab
        val currentUrl = uiController!!.getTabModel().currentTab?.url

        popupView.findViewById<ImageButton>(R.id.back_option).setOnClickListener {
            currentView?.goBack()
        }
        popupView.findViewById<ImageButton>(R.id.forward_option).setOnClickListener {
            currentView?.goForward()
        }
        popupView.findViewById<ImageButton>(R.id.close_option).setOnClickListener {
            if(Build.VERSION.SDK_INT >= 21){
                activity.finishAndRemoveTask()
            }
            else{
                activity.finish()
            }
        }

        // SafeWeb: no chooser that can hand the address to another browser, so the button is
        // never shown. Share stays; that is him sending a link, not the browser escaping.
        popupView.findViewById<ImageButton>(R.id.open_in_app).visibility = View.GONE

        popupView.findViewById<ImageButton>(R.id.bookmark_option).setOnClickListener {
            val bookmark = Bookmark.Entry(currentUrl!!, currentView!!.title, 0, Bookmark.Folder.Root)
            activity.bookmarksDialogBuilder.showAddBookmarkDialog(activity, uiController!!, bookmark)
        }

        val container =  popupView.findViewById<ConstraintLayout>(R.id.transparent_container)

        if(userPreferences.navbar){
            popupView.findViewById<LinearLayout>(R.id.topBar).visibility = View.GONE
            val noTopMenu = TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, 56f, r.displayMetrics).roundToInt()
           container.setPadding(container.paddingLeft, container.paddingTop - noTopMenu, container.paddingRight, container.paddingBottom)
        }

        val menu = mutableListOf(
                MenuDividerClass(),
                MenuItemClass("new_tab", R.string.action_new_tab, R.drawable.ic_round_add, true),
                MenuItemClass("new_private_tab", R.string.action_incognito, R.drawable.incognito_mode, true),
                MenuDividerClass(),
                MenuItemClass("share", R.string.action_share, R.drawable.ic_share_black, true),
                MenuItemClass("open_in_app", R.string.open_in_app, R.drawable.ic_round_open_in_new, false),
                MenuItemClass("translate", R.string.translator, R.drawable.translate, userPreferences.translateExtension),
                MenuItemClass("print", R.string.action_print, R.drawable.ic_round_print, true),
                MenuDividerClass(),
                MenuItemClass("history", R.string.action_history, R.drawable.ic_history, true),
                MenuItemClass("bookmarks", R.string.action_bookmarks, R.drawable.ic_action_star, true),
                MenuItemClass("downloads", R.string.action_downloads, R.drawable.ic_file_download_black, true),
                MenuDividerClass(),
                MenuItemClass("find_in_page", R.string.action_find, R.drawable.ic_search, true),
                MenuItemClass(
                        "reader_mode",
                        R.string.safeweb_reader_title,
                        R.drawable.ic_reader,
                        currentUrl != null && !currentUrl.isSpecialUrl() &&
                            (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))
                ),
                MenuItemClass("copy_link", R.string.dialog_copy_link, R.drawable.ic_content_copy_black, true),
                // The title carries the state, because a menu item that only says "Desktop mode"
                // leaves him guessing whether the page he is looking at is already desktop.
                MenuItemClass(
                        "desktop_mode",
                        if (currentView?.toggleDesktop == true) R.string.safeweb_menu_desktop_on
                        else R.string.safeweb_menu_desktop_off,
                        R.drawable.ic_action_desktop,
                        currentUrl?.isSpecialUrl() == false
                ),
                MenuItemClass("block_site", R.string.safeweb_menu_block_site, R.drawable.ic_block, true),
                MenuDividerClass(),
                MenuItemClass("add_to_homepage", R.string.action_add_to_homescreen, R.drawable.ic_round_smartphone, true),
                MenuItemClass("settings", R.string.settings, R.drawable.ic_round_settings, true)
        )

        val incognitoMenu = mutableListOf(
                MenuItemClass("new_tab", R.string.action_new_tab, R.drawable.ic_round_add, true),
                MenuDividerClass(),
                MenuItemClass("print", R.string.action_print, R.drawable.ic_round_print, true),
                MenuItemClass("find_in_page", R.string.action_find, R.drawable.ic_search, true),
                MenuItemClass(
                        "reader_mode",
                        R.string.safeweb_reader_title,
                        R.drawable.ic_reader,
                        currentUrl != null && !currentUrl.isSpecialUrl() &&
                            (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))
                ),
                MenuItemClass("copy_link", R.string.dialog_copy_link, R.drawable.ic_content_copy_black, true),
                MenuItemClass("add_to_homepage", R.string.action_add_to_homescreen, R.drawable.ic_round_smartphone, true),
                MenuDividerClass(),
                MenuItemClass("bookmarks", R.string.action_bookmarks, R.drawable.ic_action_star, true),
                MenuDividerClass(),
                MenuItemClass("settings", R.string.settings, R.drawable.ic_round_settings, true),
                MenuItemClass("exit_private", R.string.quit_private, R.drawable.incognito_mode, true)
        )

        val finalMenu = if(activity.isIncognito()) incognitoMenu else menu
        finalMenu.removeAll { it is MenuItemClass && !it.enabled }
        if (userPreferences.bottomBar) finalMenu.reverse()

        //Set the location of the window on the screen
        if (userPreferences.bottomBar) {
            popupWindow.animationStyle = R.style.ToolbarAnimReverse
            popupWindow.showAtLocation(view, Gravity.BOTTOM or Gravity.END, 0, 0)
            relView.gravity = Gravity.BOTTOM
        } else {
            popupWindow.animationStyle = R.style.ToolbarAnim
            popupWindow.showAtLocation(view, Gravity.TOP or Gravity.END, 0, 0)
        }

        popupWindow.setBackgroundDrawable(ColorDrawable(panelColor))

        val adapter = MenuItemAdapter(view.context, finalMenu, darkMenu)
        list = popupView.findViewById(R.id.menuList)
        list?.adapter = adapter
        list?.setOnItemClickListener { parent, listView, position, id ->
            if(finalMenu[position] !is MenuItemClass){
                return@setOnItemClickListener
            }

            when((finalMenu[position] as MenuItemClass).id){
                "new_tab" -> uiController!!.newTabButtonClicked() // 0 - New tab
                "new_private_tab" -> view.context.startActivity(Intent(view.context, IncognitoActivity::class.java)) // 1 - New incognito tab
                "share" -> IntentUtils(activity).shareUrl(currentUrl, currentView?.title) // 2 - Share
                "print" -> currentView!!.webView?.let { currentView.createWebPagePrint(it) } // 3 - Print
                "history" -> view.context.startActivity(Intent(view.context, HistoryActivity::class.java)) // 4 - History
                // The resumable downloader writes its records to the app's own store, and the
                // legacy in-tab page reads a different one, so this opens the screen that reads
                // what was actually written.
                "downloads" -> view.context.startActivity(Intent(view.context, com.cookiegames.smartcookie.download.DownloadActivity::class.java)) // 5 - Download
                "find_in_page" -> activity.findInPage() // 6 - Find in Page
                "reader_mode" -> com.safeweb.browser.reader.ReaderLauncher.open(activity, currentView)
                "copy_link" -> {
                    if (currentUrl != null && !currentUrl.isSpecialUrl()) { // 7 - Copy link
                        activity.clipboardManager.copyToClipboard(currentUrl)
                        activity.snackbar(R.string.message_link_copied)
                    }
                }
                "block_site" -> blockCurrentSite(activity, currentUrl) { currentView?.reload() }
                "desktop_mode" -> {
                    val nowOn = currentView?.toggleDesktopMode() == true
                    activity.snackbar(
                            if (nowOn) R.string.safeweb_menu_desktop_on
                            else R.string.safeweb_desktop_off_toast
                    )
                }
                "add_to_homepage" -> {
                    if (currentView != null
                            && currentView.url.isNotBlank()
                            && !currentView.url.isSpecialUrl()) { // 8 - Add to Homepage
                        HistoryEntry(currentView.url, currentView.title).also {
                            Utils.createShortcut(activity, it, currentView.favicon ?: activity.webPageBitmap!!)
                        }
                    }
                }
                "bookmarks" -> activity.openBookmarksDrawer() // 9 - Bookmarks
                "settings" -> {
                    val settings = Intent(view.context, SettingsActivity::class.java) // 11 - Settings
                    view.context.startActivity(settings)
                }
                "exit_private" -> {
                    view.context.startActivity(Intent(view.context, BrowserActivity::class.java))
                    activity.finish()
                }
                "translate" -> {
                    val locale = Resources.getSystem().configuration.locale
                    currentView?.loadUrl("https://www.translatetheweb.com/?from=&to=$locale&dl=$locale&a=$currentUrl")
                }
                "open_in_app" -> popupWindow.dismiss() // SafeWeb: never leaves the browser
            }
            popupWindow.dismiss()
        }
    }
}