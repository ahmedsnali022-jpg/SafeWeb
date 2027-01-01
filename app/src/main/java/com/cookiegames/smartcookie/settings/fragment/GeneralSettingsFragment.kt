package com.cookiegames.smartcookie.settings.fragment

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import com.cookiegames.smartcookie.extensions.resizeAndShow
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.cookiegames.smartcookie.AppTheme
import com.cookiegames.smartcookie.MainActivity
import com.cookiegames.smartcookie.R
import com.cookiegames.smartcookie.browser.JavaScriptChoice
import com.cookiegames.smartcookie.browser.ProxyChoice
import com.cookiegames.smartcookie.browser.SuggestionNumChoice
import com.cookiegames.smartcookie.di.injector
import com.cookiegames.smartcookie.dialog.BrowserDialog
import com.cookiegames.smartcookie.extensions.withSingleChoiceItems
import com.cookiegames.smartcookie.preference.UserPreferences
import com.cookiegames.smartcookie.html.homepage.HomePageFactory
import com.cookiegames.smartcookie.search.SearchEngineProvider
import com.safeweb.browser.StartPageBackground
import com.cookiegames.smartcookie.search.Suggestions
import com.cookiegames.smartcookie.search.engine.BaseSearchEngine
import com.cookiegames.smartcookie.search.engine.CustomSearch
import com.cookiegames.smartcookie.utils.FileUtils
import com.cookiegames.smartcookie.utils.ProxyUtils
import com.cookiegames.smartcookie.utils.ThemeUtils
import javax.inject.Inject


/**
 * The general settings of the app.
 */
class GeneralSettingsFragment : AbstractSettingsFragment() {

    @Inject lateinit var searchEngineProvider: SearchEngineProvider
    @Inject lateinit var userPreferences: UserPreferences
    @Inject lateinit var homePageFactory: HomePageFactory

    private lateinit var proxyChoices: Array<String>

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.preference_general)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        injector.inject(this)

        proxyChoices = resources.getStringArray(R.array.proxy_choices_array)

        clickableDynamicPreference(
                preference = SETTINGS_LANGUAGE,
                summary = languageSummary(),
                onClick = ::showLanguagePicker
        )


        clickableDynamicPreference(
                preference = SETTINGS_PROXY,
                summary = userPreferences.proxyChoice.toSummary(),
                onClick = ::showProxyPicker
        )

        clickableDynamicPreference(
                preference = SETTINGS_USER_AGENT,
                summary = choiceToUserAgent(userPreferences.userAgentChoice),
                onClick = ::showUserAgentChooserDialog
        )

        clickableDynamicPreference(
                preference = SETTINGS_DOWNLOAD,
                summary = userPreferences.downloadDirectory,
                onClick = ::showDownloadLocationDialog
        )
        val stringArraySuggestions = resources.getStringArray(R.array.suggestion_name_array)

       clickableDynamicPreference(
               preference = SETTINGS_SUGGESTIONS_NUM,
               summary = stringArraySuggestions[userPreferences.suggestionChoice.value],
               onClick = ::showSuggestionNumPicker
       )

        clickableDynamicPreference(
                preference = SETTINGS_SEARCH_ENGINE,
                summary = getSearchEngineSummary(searchEngineProvider.provideSearchEngine()),
                onClick = ::showSearchProviderDialog
        )

        clickableDynamicPreference(
                preference = SETTINGS_SUGGESTIONS,
                summary = searchSuggestionChoiceToTitle(Suggestions.from(userPreferences.searchSuggestionChoice)),
                onClick = ::showSearchSuggestionsDialog
        )

        clickableDynamicPreference(
                preference = SETTINGS_BLOCK_JAVASCRIPT,
                summary = userPreferences.javaScriptChoice.toSummary(),
                onClick = ::showJavaScriptPicker
        )

        switchPreference(
                preference = SETTINGS_ALL_TABS,
                isChecked = userPreferences.allTabs,
                onCheckChange = { userPreferences.allTabs = it }
        )

        switchPreference(
                preference = SETTINGS_IMAGES,
                isChecked = userPreferences.blockImagesEnabled,
                onCheckChange = { userPreferences.blockImagesEnabled = it }
        )

        switchPreference(
                preference = SETTINGS_FORCE_ZOOM,
                isChecked = userPreferences.forceZoom,
                onCheckChange = { userPreferences.forceZoom = it }
        )

        switchPreference(
                preference = SETTINGS_SAVEDATA,
                isChecked = userPreferences.saveDataEnabled,
                onCheckChange = { userPreferences.saveDataEnabled = it }
        )

        switchPreference(
                preference = SETTINGS_TRANSLATE,
                isChecked = userPreferences.translateExtension,
                onCheckChange = { userPreferences.translateExtension = it }
        )

        switchPreference(
                preference = SETTINGS_AMP,
                isChecked = userPreferences.noAmp,
                onCheckChange = { userPreferences.noAmp = it }
        )

        switchPreference(
                preference = SETTINGS_JAVASCRIPT,
                isChecked = userPreferences.javaScriptEnabled,
                onCheckChange = { userPreferences.javaScriptEnabled = it }
        )

        switchPreference(
                preference = SETTINGS_COLOR_MODE,
                isChecked = userPreferences.colorModeEnabled,
                onCheckChange = { userPreferences.colorModeEnabled = it }
        )

        switchPreference(
                preference = SETTINGS_LAST_TAB,
                isChecked = userPreferences.closeOnLastTab,
                onCheckChange = { userPreferences.closeOnLastTab = it }
        )

        // The rows this screen actually shows. Text size and the search engine are here
        // because they are the two he keeps using; the keys must match preference_general.xml
        // exactly, or the row draws and does nothing, which is what happened to both.
        clickableDynamicPreference(
                preference = SETTINGS_TEXT_SIZE,
                summary = textSizeSummary(),
                onClick = { showTextSizePicker() }
        )

        clickableDynamicPreference(
                preference = SETTINGS_THEME,
                summary = themeSummary(),
                onClick = { showThemePicker() }
        )

        clickableDynamicPreference(
                preference = SETTINGS_START_PAGE,
                summary = startPageSummary(),
                onClick = { showStartPagePicker() }
        )

        clickableDynamicPreference(
                preference = SETTINGS_START_BACKGROUND,
                summary = startBackgroundSummary(),
                onClick = { showStartBackgroundPicker() }
        )

        switchPreference(
                preference = SETTINGS_HIDE_URL_BAR,
                isChecked = userPreferences.hideUrlBarOnScroll,
                onCheckChange = { userPreferences.hideUrlBarOnScroll = it }
        )

        switchPreference(
                preference = SETTINGS_TAB_FREEZE,
                isChecked = userPreferences.tabFreezeEnabled,
                onCheckChange = { userPreferences.tabFreezeEnabled = it }
        )

        clickableDynamicPreference(
                preference = SETTINGS_TAB_FREEZE_TIMEOUT,
                summary = tabFreezeTimeoutSummary(),
                onClick = { showTabFreezeTimeoutPicker() }
        )

        switchPreference(
                preference = SETTINGS_DESKTOP_DEFAULT,
                isChecked = userPreferences.desktopModeDefault,
                onCheckChange = { userPreferences.desktopModeDefault = it }
        )

        switchPreference(
                preference = SETTINGS_DOWNLOAD_SAFETY,
                isChecked = userPreferences.downloadSafetyCheck,
                onCheckChange = { userPreferences.downloadSafetyCheck = it }
        )

        switchPreference(
                preference = SETTINGS_PRECONNECT,
                isChecked = userPreferences.preconnectEnabled,
                onCheckChange = { userPreferences.preconnectEnabled = it }
        )

        switchPreference(
                preference = SETTINGS_PREFETCH,
                isChecked = userPreferences.prefetchEnabled,
                onCheckChange = { userPreferences.prefetchEnabled = it }
        )

        clickableDynamicPreference(
                preference = SETTINGS_DATA_SAVER,
                summary = dataSaverSummary(),
                onClick = { showDataSaverPicker() }
        )

        clickableDynamicPreference(
                preference = SETTINGS_SPEED_CACHE,
                summary = getString(R.string.safeweb_web_cache_measuring),
                onClick = { clearWebCache() }
        )
        refreshCacheSummary()

    }

    private fun dataSaverSummary(): String {
        val mode = when {
            userPreferences.dataSaverMode == com.safeweb.browser.speed.DataSaverMode.ON ->
                getString(R.string.safeweb_data_saver_on)
            userPreferences.dataSaverMode == com.safeweb.browser.speed.DataSaverMode.AUTO ->
                getString(R.string.safeweb_data_saver_auto)
            // A stored Save-Data "on" from an older install is honoured as On.
            userPreferences.saveDataEnabled -> getString(R.string.safeweb_data_saver_on)
            else -> getString(R.string.safeweb_data_saver_off)
        }
        return mode + " — " + getString(R.string.safeweb_data_saver_summary)
    }

    private fun showDataSaverPicker() {
        val options = arrayOf(
                getString(R.string.safeweb_data_saver_off),
                getString(R.string.safeweb_data_saver_on),
                getString(R.string.safeweb_data_saver_auto))
        val current = when {
            userPreferences.dataSaverMode == com.safeweb.browser.speed.DataSaverMode.ON -> 1
            userPreferences.dataSaverMode == com.safeweb.browser.speed.DataSaverMode.AUTO -> 2
            userPreferences.saveDataEnabled -> 1
            else -> 0
        }
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_data_saver)
                .setSingleChoiceItems(options, current) { dialog, which ->
                    userPreferences.dataSaverMode = when (which) {
                        1 -> com.safeweb.browser.speed.DataSaverMode.ON
                        2 -> com.safeweb.browser.speed.DataSaverMode.AUTO
                        else -> com.safeweb.browser.speed.DataSaverMode.OFF
                    }
                    // The legacy Save-Data flag follows the picker, so the two never
                    // disagree about what he asked for.
                    userPreferences.saveDataEnabled = which != 0
                    findPreference<androidx.preference.Preference>(SETTINGS_DATA_SAVER)
                            ?.summary = dataSaverSummary()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun refreshCacheSummary() {
        val context = context ?: return
        com.safeweb.browser.speed.WebCacheManager.sizeBytesAsync(context) { size ->
            if (!isAdded) return@sizeBytesAsync
            findPreference<androidx.preference.Preference>(SETTINGS_SPEED_CACHE)?.summary =
                    getString(
                            R.string.safeweb_web_cache_summary,
                            com.safeweb.browser.speed.SpeedPolicy.formatBytes(size),
                    )
        }
    }

    private fun clearWebCache() {
        val activity = activity ?: return
        // The WebView's own cache only. Deleting the app cache directory took the HTTP cache
        // and everything else in it with no way to tell what a running WebView still holds
        // open, so the one supported call does the clearing.
        android.webkit.WebView(activity).apply {
            clearCache(true)
            destroy()
        }
        Toast.makeText(activity, R.string.message_cache_cleared, Toast.LENGTH_LONG).show()
        refreshCacheSummary()
    }

    // ---- the rows this screen shows -------------------------------------------------

    private fun textSizeSummary(): String = getString(R.string.text_size_value, userPreferences.textSize)

    private fun showTextSizePicker() {
        val maxValue = 7
        val builder = MaterialAlertDialogBuilder(requireContext())
        val customView = (layoutInflater.inflate(R.layout.dialog_seek_bar, null) as LinearLayout).apply {
            val sample = TextView(requireContext()).apply {
                setText(R.string.untitled)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                gravity = Gravity.CENTER_HORIZONTAL
            }
            addView(sample)
            val label = TextView(requireContext()).apply {
                setText(R.string.untitled)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                gravity = Gravity.CENTER_HORIZONTAL
            }
            addView(label)
            val listener = TextSizeListener(sample, label)
            findViewById<SeekBar>(R.id.text_size_seekbar).apply {
                setOnSeekBarChangeListener(listener)
                max = maxValue
                progress = maxValue - userPreferences.textSize
                listener.onProgressChanged(this, progress, false)
            }
        }
        builder.setView(customView)
                .setTitle(R.string.title_text_size)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val bar = customView.findViewById<SeekBar>(R.id.text_size_seekbar)
                    userPreferences.textSize = maxValue - bar.progress
                    findPreference<androidx.preference.Preference>(SETTINGS_TEXT_SIZE)?.summary = textSizeSummary()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private class TextSizeListener(
            private val sample: TextView,
            private val label: TextView
    ) : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
            sample.textSize = 12f + progress * 4f
            label.text = (progress * 15 + 40).toString() + "%"
        }

        override fun onStartTrackingTouch(bar: SeekBar) {}

        override fun onStopTrackingTouch(bar: SeekBar) {}
    }

    private fun themeSummary(): String = when {
        userPreferences.themeFollowSystem -> getString(R.string.safeweb_theme_follow)
        userPreferences.useTheme == AppTheme.LIGHT -> getString(R.string.safeweb_theme_light)
        else -> getString(R.string.safeweb_theme_dark)
    }

    /**
     * One place sets the theme: the stored pair that every screen reads, and the delegate that
     * applies it to the whole app. Nothing else keeps a second copy of this choice.
     */
    private fun showThemePicker() {
        val options = arrayOf(
                getString(R.string.safeweb_theme_light),
                getString(R.string.safeweb_theme_dark),
                getString(R.string.safeweb_theme_follow))
        val current = when {
            userPreferences.themeFollowSystem -> 2
            userPreferences.useTheme == AppTheme.LIGHT -> 0
            else -> 1
        }
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_theme)
                .setSingleChoiceItems(options, current) { dialog, which ->
                    applyTheme(which)
                    findPreference<androidx.preference.Preference>(SETTINGS_THEME)?.summary = themeSummary()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun applyTheme(which: Int) {
        when (which) {
            0 -> {
                userPreferences.themeFollowSystem = false
                userPreferences.useTheme = AppTheme.LIGHT
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            }
            1 -> {
                userPreferences.themeFollowSystem = false
                userPreferences.useTheme = AppTheme.DARK
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
            }
            else -> {
                userPreferences.themeFollowSystem = true
                AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
            }
        }
    }

    private fun tabFreezeTimeoutSummary(): String =
            getString(R.string.safeweb_minutes, userPreferences.tabFreezeTimeoutMinutes)

    /** How long a background tab may sit untouched before its WebView is discarded. */
    private fun showTabFreezeTimeoutPicker() {
        val choices = com.safeweb.browser.tabs.TabFreeze.TIMEOUT_CHOICES_MINUTES
        val options = choices.map { getString(R.string.safeweb_minutes, it) }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_tab_freeze_timeout)
                .setSingleChoiceItems(
                        options,
                        choices.indexOf(userPreferences.tabFreezeTimeoutMinutes)
                ) { dialog, which ->
                    userPreferences.tabFreezeTimeoutMinutes = choices[which]
                    findPreference<androidx.preference.Preference>(SETTINGS_TAB_FREEZE_TIMEOUT)
                            ?.summary = tabFreezeTimeoutSummary()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun startPageSummary(): String =
            getString(if (userPreferences.startPageBlank) R.string.safeweb_start_page_blank else R.string.safeweb_start_page_ours)

    /** Ours, or ours with nothing on it. A third-party homepage would need inspecting, so no. */
    private fun showStartPagePicker() {
        val options = arrayOf(
                getString(R.string.safeweb_start_page_ours),
                getString(R.string.safeweb_start_page_blank))
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_start_page)
                .setSingleChoiceItems(options, if (userPreferences.startPageBlank) 1 else 0) { dialog, which ->
                    userPreferences.startPageBlank = which == 1
                    rebuildStartPage()
                    findPreference<androidx.preference.Preference>(SETTINGS_START_PAGE)?.summary = startPageSummary()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
    }

    private fun startBackgroundSummary(): String =
            if (userPreferences.imageUrlString.isEmpty()) getString(R.string.safeweb_start_background_none)
            else getString(R.string.safeweb_start_background_set)

    private fun showStartBackgroundPicker() {
        val hasImage = userPreferences.imageUrlString.isNotEmpty()
        val options = if (hasImage) {
            arrayOf(getString(R.string.safeweb_start_background_pick), getString(R.string.safeweb_start_background_remove))
        } else {
            arrayOf(getString(R.string.safeweb_start_background_pick))
        }
        MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.safeweb_start_background)
                .setItems(options) { dialog, which ->
                    if (hasImage && which == 1) {
                        StartPageBackground.clear(requireContext())
                        userPreferences.imageUrlString = ""
                        rebuildStartPage()
                        findPreference<androidx.preference.Preference>(SETTINGS_START_BACKGROUND)?.summary = startBackgroundSummary()
                    } else {
                        pickStartBackground()
                    }
                    dialog.dismiss()
                }
                .show()
    }

    private fun pickStartBackground() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        startActivityForResult(
                Intent.createChooser(intent, getString(R.string.safeweb_start_background_pick)),
                REQUEST_START_BACKGROUND)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_START_BACKGROUND || resultCode != Activity.RESULT_OK) return
        val context = context ?: return
        val uri = data?.data ?: return
        if (!StartPageBackground.save(context, uri)) {
            Toast.makeText(context, R.string.safeweb_start_background_failed, Toast.LENGTH_SHORT).show()
            return
        }
        userPreferences.imageUrlString = "file://" + StartPageBackground.file(context).absolutePath
        rebuildStartPage()
        findPreference<androidx.preference.Preference>(SETTINGS_START_BACKGROUND)?.summary = startBackgroundSummary()
        Toast.makeText(context, R.string.safeweb_start_background_done, Toast.LENGTH_SHORT).show()
    }

    /** The page is a file on disk, so it is rebuilt now and shows the next time it opens. */
    private fun rebuildStartPage() {
        homePageFactory.buildPage()
                .subscribeOn(io.reactivex.schedulers.Schedulers.io())
                .subscribe({ }, { })
    }

    private fun showSuggestionNumPicker(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.suggestion)
            val stringArray = resources.getStringArray(R.array.suggestion_name_array)
            val values = SuggestionNumChoice.values().map {
                Pair(it, when (it) {
                    SuggestionNumChoice.THREE -> stringArray[0]
                    SuggestionNumChoice.FOUR -> stringArray[1]
                    SuggestionNumChoice.FIVE -> stringArray[2]
                    SuggestionNumChoice.SIX -> stringArray[3]
                    SuggestionNumChoice.SEVEN -> stringArray[4]
                    SuggestionNumChoice.EIGHT -> stringArray[5]
                    else -> stringArray[2]
                })
            }
            withSingleChoiceItems(values, userPreferences.suggestionChoice) {
                updateSearchNum(it, activity as Activity, summaryUpdater)
            }
            setPositiveButton(R.string.action_ok, null)
        }
    }

    private fun updateSearchNum(choice: SuggestionNumChoice, activity: Activity, summaryUpdater: SummaryUpdater) {
        val stringArray = resources.getStringArray(R.array.suggestion_name_array)

        userPreferences.suggestionChoice = choice
        summaryUpdater.updateSummary(stringArray[choice.value])
    }

    private fun ProxyChoice.toSummary(): String {
        val stringArray = resources.getStringArray(R.array.proxy_choices_array)
        return when (this) {
            ProxyChoice.NONE -> stringArray[0]
            ProxyChoice.ORBOT -> stringArray[1]
            ProxyChoice.I2P -> stringArray[2]
            ProxyChoice.MANUAL -> "${userPreferences.proxyHost}:${userPreferences.proxyPort}"
        }
    }

    private fun showProxyPicker(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.http_proxy)
            val stringArray = resources.getStringArray(R.array.proxy_choices_array)
            val values = ProxyChoice.values().map {
                Pair(it, when (it) {
                    ProxyChoice.NONE -> stringArray[0]
                    ProxyChoice.ORBOT -> stringArray[1]
                    ProxyChoice.I2P -> stringArray[2]
                    ProxyChoice.MANUAL -> stringArray[3]
                })
            }
            withSingleChoiceItems(values, userPreferences.proxyChoice) {
                updateProxyChoice(it, activity as Activity, summaryUpdater)
            }
            setPositiveButton(R.string.action_ok, null)
        }
    }

    private fun updateProxyChoice(choice: ProxyChoice, activity: Activity, summaryUpdater: SummaryUpdater) {
        val sanitizedChoice = ProxyUtils.sanitizeProxyChoice(choice, activity)
        if (sanitizedChoice == ProxyChoice.MANUAL) {
            showManualProxyPicker(activity, summaryUpdater)
        }

        userPreferences.proxyChoice = sanitizedChoice
        summaryUpdater.updateSummary(sanitizedChoice.toSummary())
    }

    private fun showManualProxyPicker(activity: Activity, summaryUpdater: SummaryUpdater) {
        val v = activity.layoutInflater.inflate(R.layout.dialog_manual_proxy, null)
        val eProxyHost = v.findViewById<TextView>(R.id.proxyHost)
        val eProxyPort = v.findViewById<TextView>(R.id.proxyPort)

        // Limit the number of characters since the port needs to be of type int
        // Use input filters to limit the EditText length and determine the max
        // length by using length of integer MAX_VALUE
        val maxCharacters = Integer.MAX_VALUE.toString().length
        eProxyPort.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(maxCharacters - 1))

        eProxyHost.text = userPreferences.proxyHost
        eProxyPort.text = userPreferences.proxyPort.toString()

        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.manual_proxy)
            setView(v)
            setPositiveButton(R.string.action_ok) { _, _ ->
                val proxyHost = eProxyHost.text.toString()
                val proxyPort = try {
                    // Try/Catch in case the user types an empty string or a number
                    // larger than max integer
                    Integer.parseInt(eProxyPort.text.toString())
                } catch (ignored: NumberFormatException) {
                    userPreferences.proxyPort
                }

                userPreferences.proxyHost = proxyHost
                userPreferences.proxyPort = proxyPort
                summaryUpdater.updateSummary("$proxyHost:$proxyPort")
            }
        }
    }

    private fun choiceToUserAgent(index: Int) = when (index) {
        1 -> resources.getString(R.string.agent_default)
        2 -> resources.getString(R.string.agent_desktop)
        3 -> resources.getString(R.string.agent_mobile)
        4 -> resources.getString(R.string.agent_custom)
        else -> resources.getString(R.string.agent_default)
    }

    private fun showUserAgentChooserDialog(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(resources.getString(R.string.title_user_agent))
            setSingleChoiceItems(R.array.user_agent, userPreferences.userAgentChoice - 1) { _, which ->
                userPreferences.userAgentChoice = which + 1
                summaryUpdater.updateSummary(choiceToUserAgent(userPreferences.userAgentChoice))
                when (which) {
                    in 0..2 -> Unit
                    3 -> {
                        summaryUpdater.updateSummary(resources.getString(R.string.agent_custom))
                        showCustomUserAgentPicker(summaryUpdater)
                    }
                }
            }
            setPositiveButton(resources.getString(R.string.action_ok), null)
        }
    }

    private fun showCustomUserAgentPicker(summaryUpdater: SummaryUpdater) {
        activity?.let {
            BrowserDialog.showEditText(it,
                    R.string.title_user_agent,
                    R.string.title_user_agent,
                    userPreferences.userAgentString,
                    R.string.action_ok) { s ->
                userPreferences.userAgentString = s
                summaryUpdater.updateSummary(it.getString(R.string.agent_custom))
            }
        }
    }

    private fun showDownloadLocationDialog(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(resources.getString(R.string.title_download_location))
            val n: Int = if (userPreferences.downloadDirectory.contains(Environment.DIRECTORY_DOWNLOADS)) {
                0
            } else {
                1
            }

            setSingleChoiceItems(R.array.download_folder, n) { _, which ->
                when (which) {
                    0 -> {
                        userPreferences.downloadDirectory = FileUtils.DEFAULT_DOWNLOAD_PATH
                        summaryUpdater.updateSummary(FileUtils.DEFAULT_DOWNLOAD_PATH)
                    }
                    1 -> {
                        showCustomDownloadLocationPicker(summaryUpdater)
                    }
                }
            }
            setPositiveButton(resources.getString(R.string.action_ok), null)
        }
    }


    private fun showCustomDownloadLocationPicker(summaryUpdater: SummaryUpdater) {
        activity?.let { activity ->
            val dialogView = LayoutInflater.from(activity).inflate(R.layout.dialog_edit_text, null)
            val getDownload = dialogView.findViewById<EditText>(R.id.dialog_edit_text)

            val errorColor = ContextCompat.getColor(activity, R.color.error_red)
            val regularColor = ThemeUtils.getTextColor(activity)
            getDownload.setTextColor(regularColor)
            getDownload.addTextChangedListener(DownloadLocationTextWatcher(getDownload, errorColor, regularColor))
            getDownload.setText(userPreferences.downloadDirectory)

            BrowserDialog.showCustomDialog(activity) {
                setTitle(R.string.title_download_location)
                setView(dialogView)
                setPositiveButton(R.string.action_ok) { _, _ ->
                    var text = getDownload.text.toString()
                    text = FileUtils.addNecessarySlashes(text)
                    userPreferences.downloadDirectory = text
                    summaryUpdater.updateSummary(text)
                }
            }
        }
    }

    private class DownloadLocationTextWatcher(
            private val getDownload: EditText,
            private val errorColor: Int,
            private val regularColor: Int
    ) : TextWatcher {

        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}

        override fun afterTextChanged(s: Editable) {
            if (!FileUtils.isWriteAccessAvailable(s.toString())) {
                this.getDownload.setTextColor(this.errorColor)
            } else {
                this.getDownload.setTextColor(this.regularColor)
            }
        }
    }

    private fun getSearchEngineSummary(baseSearchEngine: BaseSearchEngine): String {
        return if (baseSearchEngine is CustomSearch) {
            baseSearchEngine.queryUrl
        } else {
            getString(baseSearchEngine.titleRes)
        }
    }

    private fun convertSearchEngineToString(searchEngines: List<BaseSearchEngine>): Array<CharSequence> =
        searchEngines.map { getString(it.titleRes) }.toTypedArray()

    private fun showSearchProviderDialog(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(resources.getString(R.string.title_search_engine))

            val searchEngineList = searchEngineProvider.provideAllSearchEngines()

            val chars = convertSearchEngineToString(searchEngineList)

            val n = userPreferences.searchChoice

            setSingleChoiceItems(chars, n) { _, which ->
                val searchEngine = searchEngineList[which]

                // Store the search engine preference
                val preferencesIndex = searchEngineProvider.mapSearchEngineToPreferenceIndex(searchEngine)
                userPreferences.searchChoice = preferencesIndex

                if (searchEngine is CustomSearch) {
                    // Show the URL picker
                    showCustomSearchDialog(searchEngine, summaryUpdater)
                } else {
                    // Set the new search engine summary
                    summaryUpdater.updateSummary(getSearchEngineSummary(searchEngine))
                }
            }
            setPositiveButton(R.string.action_ok, null)
        }
    }

    private fun showCustomSearchDialog(customSearch: CustomSearch, summaryUpdater: SummaryUpdater) {
        activity?.let {
            BrowserDialog.showEditText(
                    it,
                    R.string.search_engine_custom,
                    R.string.search_engine_custom,
                    userPreferences.searchUrl,
                    R.string.action_ok
            ) { searchUrl ->
                userPreferences.searchUrl = searchUrl
                summaryUpdater.updateSummary(getSearchEngineSummary(customSearch))
            }

        }
    }

    private fun JavaScriptChoice.toSummary(): String {
        val stringArray = resources.getStringArray(R.array.block_javascript)
        return when (this) {
            JavaScriptChoice.NONE -> stringArray[0]
            JavaScriptChoice.WHITELIST -> userPreferences.siteBlockNames
            JavaScriptChoice.BLACKLIST -> userPreferences.siteBlockNames
        }
    }

    private fun languageSummary(): String = when (userPreferences.appLanguage) {
        "ar" -> getString(R.string.safeweb_language_arabic)
        "en" -> getString(R.string.safeweb_language_english)
        else -> getString(R.string.safeweb_language_system)
    }

    private fun showLanguagePicker(summaryUpdater: SummaryUpdater) {
        val choices = listOf(
                "system" to getString(R.string.safeweb_language_system),
                "ar" to getString(R.string.safeweb_language_arabic),
                "en" to getString(R.string.safeweb_language_english)
        )
        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.safeweb_language)
            withSingleChoiceItems(choices, userPreferences.appLanguage) {
                applyLanguage(it, summaryUpdater)
            }
            setNegativeButton(R.string.action_cancel, null)
        }
    }

    /** SafeWeb: set the app's own language, then restart so every screen picks it up. */
    private fun applyLanguage(tag: String, summaryUpdater: SummaryUpdater) {
        if (userPreferences.appLanguage == tag) return
        userPreferences.appLanguage = tag
        summaryUpdater.updateSummary(languageSummary())
        AppCompatDelegate.setApplicationLocales(
                if (tag == "system") LocaleListCompat.getEmptyLocaleList()
                else LocaleListCompat.forLanguageTags(tag))
        val ctx = activity ?: return
        ctx.finishAffinity()
        ctx.startActivity(Intent(ctx, MainActivity::class.java))
    }

    private fun showJavaScriptPicker(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.block_javascript)
            val stringArray = resources.getStringArray(R.array.block_javascript)
            val values = JavaScriptChoice.values().map {
                Pair(it, when (it) {
                    JavaScriptChoice.NONE -> stringArray[0]
                    JavaScriptChoice.WHITELIST -> stringArray[1]
                    JavaScriptChoice.BLACKLIST -> stringArray[2]
                })
            }
            withSingleChoiceItems(values, userPreferences.javaScriptChoice) {
                updateJavaScriptChoice(it, activity as Activity, summaryUpdater)
            }
            setPositiveButton(R.string.action_ok, null)
        }
    }

    private fun updateJavaScriptChoice(choice: JavaScriptChoice, activity: Activity, summaryUpdater: SummaryUpdater) {
        if (choice == JavaScriptChoice.WHITELIST || choice == JavaScriptChoice.BLACKLIST) {
            showManualJavaScriptPicker(activity, summaryUpdater, choice)
        }

        userPreferences.javaScriptChoice = choice
        summaryUpdater.updateSummary(choice.toSummary())
    }

    private fun showManualJavaScriptPicker(activity: Activity, summaryUpdater: SummaryUpdater, choice: JavaScriptChoice) {
        val v = activity.layoutInflater.inflate(R.layout.site_block, null)
        val blockedSites = v.findViewById<TextView>(R.id.siteBlock)
        // Limit the number of characters since the port needs to be of type int
        // Use input filters to limit the EditText length and determine the max
        // length by using length of integer MAX_VALUE
        val maxCharacters = Integer.MAX_VALUE.toString().length

        blockedSites.text = userPreferences.javaScriptBlocked

        BrowserDialog.showCustomDialog(activity) {
            setTitle(R.string.block_javascript)
            setView(v)
            setPositiveButton(R.string.action_ok) { _, _ ->
                val proxyHost = blockedSites.text.toString()
                userPreferences.javaScriptBlocked = proxyHost
                if(choice.toString() == "BLACKLIST"){
                    summaryUpdater.updateSummary(getText(R.string.listed_javascript).toString())
                }
                else{
                    summaryUpdater.updateSummary(getText(R.string.unlisted_javascript).toString())
                }

            }
        }
    }

    private fun searchSuggestionChoiceToTitle(choice: Suggestions): String =
        when (choice) {
            Suggestions.GOOGLE -> getString(R.string.powered_by_google)
            Suggestions.DUCK -> getString(R.string.powered_by_duck)
            Suggestions.BAIDU -> getString(R.string.powered_by_baidu)
            Suggestions.NAVER -> getString(R.string.powered_by_naver)
            Suggestions.COOKIE -> getString(R.string.powered_by_naver)
            Suggestions.NONE -> getString(R.string.search_suggestions_off)
        }

    private fun showSearchSuggestionsDialog(summaryUpdater: SummaryUpdater) {
        BrowserDialog.showCustomDialog(activity) {
            setTitle(resources.getString(R.string.search_suggestions))

            val currentChoice = when (Suggestions.from(userPreferences.searchSuggestionChoice)) {
                Suggestions.GOOGLE -> 0
                Suggestions.DUCK -> 1
                Suggestions.BAIDU -> 2
                Suggestions.NAVER -> 3
                Suggestions.COOKIE -> 4
                Suggestions.NONE -> 5
            }

            setSingleChoiceItems(R.array.suggestions, currentChoice) { _, which ->
                val suggestionsProvider = when (which) {
                    0 -> Suggestions.GOOGLE
                    1 -> Suggestions.DUCK
                    2 -> Suggestions.BAIDU
                    3 -> Suggestions.NAVER
                    4 -> Suggestions.COOKIE
                    5 -> Suggestions.NONE
                    else -> Suggestions.GOOGLE
                }
                userPreferences.searchSuggestionChoice = suggestionsProvider.index
                summaryUpdater.updateSummary(searchSuggestionChoiceToTitle(suggestionsProvider))
                Toast.makeText(context, getText(R.string.please_restart), Toast.LENGTH_LONG).show()
            }
            setPositiveButton(resources.getString(R.string.action_ok), null)
        }
    }

    companion object {
        private const val SETTINGS_LANGUAGE = "app_language"
        private const val SETTINGS_PROXY = "proxy"
        private const val SETTINGS_FORCE_ZOOM = "force_zoom"
        private const val SETTINGS_IMAGES = "cb_images"
        private const val SETTINGS_SAVEDATA = "savedata"
        private const val SETTINGS_JAVASCRIPT = "cb_javascript"
        private const val SETTINGS_BLOCK_JAVASCRIPT = "block_javascript"
        private const val SETTINGS_COLOR_MODE = "cb_colormode"
        private const val SETTINGS_USER_AGENT = "agent"
        private const val SETTINGS_DOWNLOAD = "download"
        private const val SETTINGS_SEARCH_ENGINE = "search"
        private const val SETTINGS_SUGGESTIONS = "suggestions_choice"
        private const val SETTINGS_SUGGESTIONS_NUM = "suggestions_number"
        private const val SETTINGS_LAST_TAB = "last_tab"
        private const val SETTINGS_TEXT_SIZE = "text_size"
        private const val SETTINGS_THEME = "theme"
        private const val SETTINGS_START_PAGE = "start_page"
        private const val SETTINGS_START_BACKGROUND = "start_page_background"
        private const val SETTINGS_HIDE_URL_BAR = "hideUrlBarOnScroll"
        private const val SETTINGS_DESKTOP_DEFAULT = "desktop_mode_default"
        private const val SETTINGS_PRECONNECT = "speed_preconnect"
        private const val SETTINGS_PREFETCH = "speed_prefetch_wifi"
        private const val SETTINGS_DATA_SAVER = "data_saver_mode"
        private const val SETTINGS_SPEED_CACHE = "speed_cache"
        private const val SETTINGS_DOWNLOAD_SAFETY = "download_safety_check"
        private const val SETTINGS_TAB_FREEZE = "tab_freeze"
        private const val SETTINGS_TAB_FREEZE_TIMEOUT = "tab_freeze_timeout"
        private const val REQUEST_START_BACKGROUND = 4401
        private const val SETTINGS_ALL_TABS = "load_tabs"
        private const val SETTINGS_TRANSLATE = "translate"
        private const val SETTINGS_AMP = "amp"
    }
}
