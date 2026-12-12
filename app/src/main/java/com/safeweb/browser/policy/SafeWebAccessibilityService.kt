package com.safeweb.browser.policy

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Reads the text of the page SafeWeb is showing, from the accessibility tree.
 *
 * Why this exists: the tree is composed across frames, including out-of-process iframes, so
 * it sees the words of a cross-origin frame that the page's own DOM cannot reach. That is the
 * one blind spot the JS inspector has.
 *
 * Hard limits, all of them deliberate:
 *  - the service config is limited to this app's own package, so it can see SafeWeb's windows
 *    and nothing else on his phone;
 *  - the text is offered to the scorer as a separate field, never merged into the DOM text, so
 *    a verdict can say which source produced it;
 *  - tree text may only ever close a page. It never opens, allows or writes to either list,
 *    and it carries no origin, so it cannot be attributed to a site;
 *  - SafeWeb's own chrome is skipped by package and by the ids the browser owns, or every page
 *    would look like it contains our address bar and our notice card;
 *  - the walk is debounced, node-capped, and skipped when the text has not changed.
 */
class SafeWebAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // The tree walk is the most expensive thing this app does on the main thread, and this
        // callback runs on it. A page the tables already settle does not need inspecting, so on
        // those pages the walk does not happen at all. A search results page, whose DOM changes
        // constantly, was the case that froze the browser.
        if (!Inspectable.wanted) return
        val root = rootInActiveWindow ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastWalk < DEBOUNCE_MS) return
        lastWalk = now
        try {
            val text = StringBuilder(2048)
            val budget = intArrayOf(MAX_NODES)
            collect(root, text, budget)
            val result = text.toString().trim()
            if (result.isEmpty() || result == lastText) return
            lastText = result
            AccessibilityText.offer(result)
        } catch (e: Exception) {
            Log.w(TAG, "tree walk failed: ${e.message}")
        } finally {
            try {
                root.recycle()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun collect(node: AccessibilityNodeInfo, out: StringBuilder, budget: IntArray) {
        if (budget[0] <= 0) return
        budget[0]--
        val pkg = node.packageName?.toString()
        // Only our own windows, and never the browser's own chrome.
        if (pkg != null && pkg != packageName) return
        val id = node.viewIdResourceName
        if (id != null && (id in SKIPPED_IDS || id.contains("toolbar") || id.contains("notice"))) {
            return
        }
        val text = node.text?.toString()
        if (!text.isNullOrBlank()) {
            out.append(text).append(' ')
            if (out.length > MAX_CHARS) return
        }
        val description = node.contentDescription?.toString()
        if (!description.isNullOrBlank()) out.append(description).append(' ')
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            try {
                collect(child, out, budget)
            } finally {
                try {
                    child.recycle()
                } catch (ignored: Exception) {
                }
            }
            if (budget[0] <= 0 || out.length > MAX_CHARS) return
        }
    }

    override fun onInterrupt() {
        AccessibilityText.clear()
    }

    override fun onDestroy() {
        AccessibilityText.clear()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SafeWebA11y"
        private const val DEBOUNCE_MS = 1500L
        private const val MAX_NODES = 4000
        private const val MAX_CHARS = 60_000

        /** Ids of SafeWeb's own chrome: the address field, the strips, the cards. */
        private val SKIPPED_IDS = setOf(
            "com.safeweb.browser:id/toolbar",
            "com.safeweb.browser:id/toolbar_content",
            "com.safeweb.browser:id/url",
            "com.safeweb.browser:id/blocked_count",
        )

        private var lastWalk = 0L
        private var lastText = ""
    }
}

/**
 * The last text the tree published, for the page inspector to pick up. Nothing here decides
 * anything: the scorer does, and the gate turns its verdict into a page.
 */
object AccessibilityText {

    @Volatile
    private var text: String? = null

    @Volatile
    private var stamp: Long = 0L

    fun offer(value: String) {
        text = value
        stamp = System.currentTimeMillis()
    }

    fun clear() {
        text = null
        stamp = 0L
    }

    /** The text if it is fresh enough to belong to the page being looked at. */
    fun latest(maxAgeMs: Long = 20_000L): String? {
        val value = text ?: return null
        if (System.currentTimeMillis() - stamp > maxAgeMs) return null
        return value
    }
}

/**
 * Whether the page on screen is one the inspector has any business reading.
 *
 * Set once per page, at the start of the load, from the tables: a host the allowlist already
 * settles is not inspected, which keeps the accessibility tree walk off the main thread on the
 * pages he visits most. Absent an answer, nothing is walked.
 */
object Inspectable {

    @Volatile
    var wanted: Boolean = false
}
