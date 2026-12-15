package com.safeweb.browser.policy

import java.util.Locale

/**
 * A brand name in front of a domain that has nothing to do with it.
 *
 * The shape from the sweep: google.com.net.rotinwest.com, where the brand and a TLD-shaped
 * label are stacked in front of a domain nobody knows. The address reads like a Google
 * address and resolves to somebody else's server.
 *
 * The test is a label that is exactly a brand name, on a host that does not sit under any of
 * that brand's own domains. A domain that merely contains the letters (notgoogle.com) does not
 * fire, and neither does a brand's own address or anything under it, because those are in the
 * home list.
 *
 * Asked on the page only, never on an asset: a real site loads scripts from brand CDNs, and
 * closing those would break ordinary pages for nothing.
 */
object BrandWordRule {

    /** Brand label, and the domains that brand actually owns. */
    private val BRANDS: Map<String, List<String>> = mapOf(
        "google" to listOf(
            "google.com", "google.co.uk", "google.com.eg", "google.de", "google.fr",
            "googleapis.com", "googleusercontent.com", "googlevideo.com", "googleblog.com",
            "gstatic.com", "withgoogle.com", "goo.gl",
        ),
        "microsoft" to listOf(
            "microsoft.com", "microsoftonline.com", "microsoftstore.com", "office.com",
            "office.net", "live.com", "outlook.com", "bing.com", "msn.com", "azure.com",
            "windows.com", "xbox.com", "skype.com", "github.com", "linkedin.com",
        ),
        "facebook" to listOf("facebook.com", "fb.com", "fbcdn.net", "messenger.com", "fb.me"),
        "whatsapp" to listOf("whatsapp.com", "whatsapp.net", "wa.me"),
        "youtube" to listOf("youtube.com", "youtu.be", "ytimg.com", "googlevideo.com"),
        "instagram" to listOf("instagram.com", "cdninstagram.com"),
        "tiktok" to listOf("tiktok.com", "tiktokcdn.com", "musical.ly"),
        "roblox" to listOf("roblox.com", "rbxcdn.com", "robloxlabs.com"),
        "ixl" to listOf("ixl.com"),
        "classroom" to listOf("classroom.google.com", "classroom.google.com.eg"),
    )

    /** The brand whose name is stacked in front of somebody else's domain, or null. */
    fun hit(host: String): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty() || !h.contains('.')) return null
        val labels = h.split('.')
        for ((brand, homes) in BRANDS) {
            if (brand !in labels) continue
            if (homes.any { h == it || h.endsWith(".$it") }) continue
            // A two-label domain whose own name is the brand is that brand's own name, not a
            // brand stacked in front of anything.
            if (labels.size == 2 && labels.first() == brand) continue
            return brand
        }
        return null
    }
}
