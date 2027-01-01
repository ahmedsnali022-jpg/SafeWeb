package com.safeweb.browser.tabs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabFreezeTest {

    private val minute = 60_000L
    private val now = 1_000 * minute

    private fun tab(
        foreground: Boolean = false,
        frozen: Boolean = false,
        lastActiveAtMs: Long = now - 30 * minute,
        loading: Boolean = false,
        media: Boolean = false,
        dirtyForm: Boolean = false,
        download: Boolean = false,
        internal: Boolean = false,
        url: String = "https://example.com/article"
    ) = TabFreeze.TabState(
        isForeground = foreground,
        isAlreadyFrozen = frozen,
        lastActiveAtMs = lastActiveAtMs,
        isLoading = loading,
        hasPlayingMedia = media,
        hasUnsavedFormInput = dirtyForm,
        hasActiveDownload = download,
        isInternalPage = internal,
        url = url
    )

    private fun decide(
        state: TabFreeze.TabState,
        enabled: Boolean = true,
        timeout: Int = 20,
        pressure: Boolean = false
    ) = TabFreeze.decide(state, now, enabled, timeout, pressure)

    @Test
    fun quietBackgroundTabFreezesAfterTheTimeout() {
        assertEquals(TabFreeze.Reason.FREEZE, decide(tab()))
        assertTrue(TabFreeze.shouldFreeze(tab(), now, true, 20))
    }

    @Test
    fun recentlyUsedTabWaits() {
        assertEquals(
            TabFreeze.Reason.TOO_RECENT,
            decide(tab(lastActiveAtMs = now - 19 * minute))
        )
        assertEquals(
            TabFreeze.Reason.FREEZE,
            decide(tab(lastActiveAtMs = now - 20 * minute))
        )
    }

    @Test
    fun theTimeoutIsConfigurable() {
        val fiveMinutesQuiet = tab(lastActiveAtMs = now - 5 * minute)
        assertEquals(TabFreeze.Reason.TOO_RECENT, decide(fiveMinutesQuiet, timeout = 20))
        assertEquals(TabFreeze.Reason.FREEZE, decide(fiveMinutesQuiet, timeout = 5))
        assertTrue(20 in TabFreeze.TIMEOUT_CHOICES_MINUTES)
        assertEquals(20, TabFreeze.DEFAULT_TIMEOUT_MINUTES)
    }

    @Test
    fun disabledNeverFreezes() {
        assertEquals(TabFreeze.Reason.DISABLED, decide(tab(), enabled = false))
        assertEquals(
            TabFreeze.Reason.DISABLED,
            decide(tab(), enabled = false, pressure = true)
        )
    }

    @Test
    fun foregroundAndAlreadyFrozenTabsAreLeftAlone() {
        assertEquals(TabFreeze.Reason.FOREGROUND, decide(tab(foreground = true)))
        assertEquals(TabFreeze.Reason.ALREADY_FROZEN, decide(tab(frozen = true)))
    }

    @Test
    fun internalAndBlankPagesAreNotWorthFreezing() {
        assertEquals(TabFreeze.Reason.INTERNAL_PAGE, decide(tab(internal = true)))
        assertEquals(TabFreeze.Reason.NO_PAGE, decide(tab(url = "")))
        assertEquals(TabFreeze.Reason.NO_PAGE, decide(tab(url = "about:blank")))
    }

    @Test
    fun busyTabsAreNeverFrozen() {
        assertEquals(TabFreeze.Reason.LOADING, decide(tab(loading = true)))
        assertEquals(TabFreeze.Reason.PLAYING_MEDIA, decide(tab(media = true)))
        assertEquals(TabFreeze.Reason.UNSAVED_FORM_INPUT, decide(tab(dirtyForm = true)))
        assertEquals(TabFreeze.Reason.ACTIVE_DOWNLOAD, decide(tab(download = true)))
    }

    @Test
    fun memoryPressureWaivesTheWaitButNotTheProtections() {
        val justUsed = tab(lastActiveAtMs = now - minute)
        assertEquals(TabFreeze.Reason.TOO_RECENT, decide(justUsed))
        assertEquals(TabFreeze.Reason.FREEZE, decide(justUsed, pressure = true))

        assertEquals(
            TabFreeze.Reason.PLAYING_MEDIA,
            decide(tab(media = true, lastActiveAtMs = now), pressure = true)
        )
        assertEquals(
            TabFreeze.Reason.UNSAVED_FORM_INPUT,
            decide(tab(dirtyForm = true, lastActiveAtMs = now), pressure = true)
        )
        assertEquals(
            TabFreeze.Reason.ACTIVE_DOWNLOAD,
            decide(tab(download = true, lastActiveAtMs = now), pressure = true)
        )
        assertEquals(
            TabFreeze.Reason.FOREGROUND,
            decide(tab(foreground = true, lastActiveAtMs = now), pressure = true)
        )
    }

    @Test
    fun oldestTabGoesFirstUnderPressure() {
        val tabs = listOf("new" to 900L, "old" to 100L, "mid" to 500L)
        val ordered = TabFreeze.oldestFirst(tabs) { it.second }
        assertEquals(listOf("old", "mid", "new"), ordered.map { it.first })
        assertFalse(ordered.isEmpty())
    }
}
