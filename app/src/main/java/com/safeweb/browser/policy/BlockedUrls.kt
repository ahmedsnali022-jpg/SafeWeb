package com.safeweb.browser.policy

import android.content.Context
import android.net.Uri

/**
 * One place that answers "would SafeWeb close this address?". Used so a page the browser
 * refused leaves nothing behind in history, recent tabs or suggestions.
 */
object BlockedUrls {

    fun hostOf(url: String): String? = runCatching {
        Uri.parse(url).host?.lowercase()?.trimEnd('.')
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun isBlocked(context: Context, url: String): Boolean {
        val host = hostOf(url) ?: return false
        if (LockState.get(context).isPermanentlyBlocked(host)) return true
        val state = DomainPolicy.state(context)
        if (state is DomainPolicy.PolicyState.Ready) {
            return state.policy.navigationDecision(host) != NavBlockReason.NONE
        }
        return false
    }
}
