package com.safeweb.browser.tabs

/**
 * Background-tab freezing: the pure decision, kept apart from the WebView so it can be
 * tested without one.
 *
 * A frozen tab has no WebView at all. What is kept is the snapshot in
 * [com.cookiegames.smartcookie.view.SmartCookieView]: the WebView state bundle (back/forward
 * history), the URL, title and favicon, the scroll position and the form values. Coming back
 * to the tab builds a fresh WebView and restores from that snapshot, so the tab list keeps
 * reading the same while the renderer process and the page's memory are gone.
 *
 * Freezing is deliberately conservative. A tab is never frozen while it is the one on
 * screen, while media is playing in it, while a download from its site is running, or while
 * it holds form input the user typed and has not sent. Those three are detected where the
 * page lives (a JavaScript probe, the download store) and handed in here as plain booleans,
 * so this file stays the one place that says what they mean.
 */
object TabFreeze {

    /** Minutes a background tab may sit untouched before it is frozen, by default. */
    const val DEFAULT_TIMEOUT_MINUTES = 20

    /** The choices the settings picker offers, in minutes. */
    val TIMEOUT_CHOICES_MINUTES = listOf(5, 10, 20, 30, 60)

    /** How often the tab manager looks for tabs that have gone quiet. */
    const val SWEEP_INTERVAL_MS = 60_000L

    /** Everything the decision needs to know about one tab. */
    data class TabState(
        val isForeground: Boolean,
        val isAlreadyFrozen: Boolean,
        /** Elapsed-realtime millis when the tab was last on screen or last loaded. */
        val lastActiveAtMs: Long,
        val isLoading: Boolean,
        val hasPlayingMedia: Boolean,
        val hasUnsavedFormInput: Boolean,
        val hasActiveDownload: Boolean,
        /** Start page, bookmarks, history and the other pages the app itself serves. */
        val isInternalPage: Boolean,
        val url: String
    )

    enum class Reason {
        FREEZE,
        DISABLED,
        FOREGROUND,
        ALREADY_FROZEN,
        INTERNAL_PAGE,
        NO_PAGE,
        LOADING,
        PLAYING_MEDIA,
        UNSAVED_FORM_INPUT,
        ACTIVE_DOWNLOAD,
        TOO_RECENT
    }

    /**
     * Whether [tab] may be frozen at [nowMs].
     *
     * [memoryPressure] is the system asking for memory back: the inactivity wait is waived,
     * because that is the moment the memory is actually needed, but every protection above
     * still holds. A playing video is not worth less than the memory it sits in.
     */
    fun decide(
        tab: TabState,
        nowMs: Long,
        enabled: Boolean,
        timeoutMinutes: Int,
        memoryPressure: Boolean = false
    ): Reason {
        if (!enabled) return Reason.DISABLED
        if (tab.isAlreadyFrozen) return Reason.ALREADY_FROZEN
        if (tab.isForeground) return Reason.FOREGROUND
        if (tab.isInternalPage) return Reason.INTERNAL_PAGE
        if (tab.url.isBlank() || tab.url == "about:blank") return Reason.NO_PAGE
        if (tab.isLoading) return Reason.LOADING
        if (tab.hasPlayingMedia) return Reason.PLAYING_MEDIA
        if (tab.hasUnsavedFormInput) return Reason.UNSAVED_FORM_INPUT
        if (tab.hasActiveDownload) return Reason.ACTIVE_DOWNLOAD
        if (!memoryPressure) {
            val timeoutMs = timeoutMinutes.coerceAtLeast(1) * 60_000L
            if (nowMs - tab.lastActiveAtMs < timeoutMs) return Reason.TOO_RECENT
        }
        return Reason.FREEZE
    }

    fun shouldFreeze(
        tab: TabState,
        nowMs: Long,
        enabled: Boolean,
        timeoutMinutes: Int,
        memoryPressure: Boolean = false
    ): Boolean = decide(tab, nowMs, enabled, timeoutMinutes, memoryPressure) == Reason.FREEZE

    /**
     * Which of [tabs] to freeze first when memory is short: the one untouched longest goes
     * first, so a pressure sweep that is interrupted halfway has still freed the tabs he is
     * least likely to come back to.
     */
    fun <T> oldestFirst(tabs: List<T>, lastActiveAtMs: (T) -> Long): List<T> =
        tabs.sortedBy(lastActiveAtMs)
}
