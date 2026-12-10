package com.safeweb.browser.customtabs

import android.net.Uri
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsSessionToken

/**
 * Makes SafeWeb a Chrome Custom Tabs provider, so an app that opens links in a custom tab
 * can route them here instead of showing them in its own WebView.
 *
 * What this does: an app that builds a [androidx.browser.customtabs.CustomTabsIntent] binds to
 * this service, and when it launches the tab Android starts SafeWeb's browser activity with the
 * URL. The page therefore loads in our WebView, which means the policy gate, the block page and
 * SafeSearch all apply exactly as they do for a typed address.
 *
 * What this does not do: an app that embeds its own WebView, or that opens links with
 * ACTION_VIEW only in its own process, never reaches this service. Nothing here can reach inside
 * another app's WebView.
 *
 * Nothing is prerendered: mayLaunchUrl answers false, so no page is fetched ahead of a tap. That
 * keeps the browser free of background network work.
 */
class SafeWebCustomTabsService : CustomTabsService() {

    override fun warmup(flags: Long): Boolean = true

    override fun newSession(sessionToken: CustomTabsSessionToken): Boolean = true

    override fun mayLaunchUrl(
        sessionToken: CustomTabsSessionToken,
        url: Uri?,
        extras: Bundle?,
        otherLikelyBundles: MutableList<Bundle>?
    ): Boolean = false

    override fun extraCommand(commandName: String, args: Bundle?): Bundle? = null

    override fun updateVisuals(sessionToken: CustomTabsSessionToken, bundle: Bundle?): Boolean = true

    override fun requestPostMessageChannel(
        sessionToken: CustomTabsSessionToken,
        postMessageOrigin: Uri
    ): Boolean = false

    override fun postMessage(
        sessionToken: CustomTabsSessionToken,
        message: String,
        extras: Bundle?
    ): Int = RESULT_FAILURE_MESSAGING_ERROR

    override fun validateRelationship(
        sessionToken: CustomTabsSessionToken,
        relation: Int,
        origin: Uri,
        extras: Bundle?
    ): Boolean = false

    override fun receiveFile(
        sessionToken: CustomTabsSessionToken,
        uri: Uri,
        purpose: Int,
        extras: Bundle?
    ): Boolean = false
}
