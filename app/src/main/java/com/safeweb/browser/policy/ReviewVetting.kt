package com.safeweb.browser.policy

import android.content.Context
import com.cookiegames.smartcookie.R
import java.util.Locale

/**
 * The check behind "Check this site again", the one button that appears on the two pages a
 * mistake can explain: a site that is on no list, and a page closed because it contained a
 * blocked word.
 *
 * It only ever looks at facts about the address. The page is the thing being judged, so its
 * text, its title, its metadata, its schema.org type and its certificate are not evidence of
 * anything and none of them is read here. Two facts can say yes:
 *
 *  - the host sits inside a namespace whose registry checks who it gives a name to, each one
 *    written down with that registry's own rule in assets/policy/vetted-namespaces.txt, and
 *  - the host is on the allowlist SafeWeb already ships.
 *
 * A site opened this way is recorded as opened by the check, so Protection shows it next to
 * the sites he allowed himself and he can take it back. Nothing leaves the phone, and nothing
 * here can lift the hard block, the adult lists, the name rule, a proxy or shared hosting:
 * those are asked first and answer for themselves.
 */
object ReviewVetting {

    sealed class Verdict {
        /** A vetted address: the site opens, and this is the fact that opened it. */
        class Pass(val why: String) : Verdict()

        /** It stays closed, and this is the line to put in front of him. */
        class Fail(val message: Int) : Verdict()
    }

    private const val ASSET_DIR = "policy"
    private const val FILE = "vetted-namespaces.txt"

    @Volatile
    private var names: List<String>? = null

    /** The vetted namespaces, lowercased, from the shipped list. */
    fun namespaces(context: Context): List<String> {
        names?.let { return it }
        synchronized(this) {
            names?.let { return it }
            val loaded = try {
                context.assets.open("$ASSET_DIR/$FILE").bufferedReader().useLines { lines ->
                    lines.map { it.substringBefore('\t').trim().lowercase(Locale.US) }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                        .toList()
                }
            } catch (e: Exception) {
                emptyList()
            }
            names = loaded
            return loaded
        }
    }

    /** The vetted namespace this host sits in, or null. */
    fun namespaceOf(context: Context, host: String): String? {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return null
        return namespaces(context).firstOrNull { h == it || h.endsWith(".$it") }
    }

    fun check(
        context: Context,
        host: String,
        url: String,
        policy: BrowserPolicy,
        userAllowed: Boolean,
    ): Verdict {
        val h = host.lowercase(Locale.US).trimEnd('.')
        if (h.isEmpty()) return Verdict.Fail(R.string.safeweb_review_fail_blocked)

        // The address level rules answer first, and none of them can be lifted from here.
        when (policy.navigationDecision(h)) {
            NavBlockReason.HARD_BLOCKED,
            NavBlockReason.ADULT_NAME,
            NavBlockReason.ADULT_SUSPECT,
            NavBlockReason.RANDOM_SUBDOMAIN,
            NavBlockReason.SHARED_HOSTING -> return Verdict.Fail(R.string.safeweb_review_fail_blocked)
            else -> Unit
        }
        // A trusted carrier is not a trusted URL, so its allowance is not passed in.
        val proxy = ProxyClass.classify(url) { target ->
            policy.navigationDecision(target) == NavBlockReason.NONE
        }
        if (proxy != null) return Verdict.Fail(R.string.safeweb_review_fail_blocked)

        namespaceOf(context, h)?.let { return Verdict.Pass(it) }
        if (policy.explicitlyAllowed(h, false)) return Verdict.Pass("allowlist")
        return Verdict.Fail(R.string.safeweb_review_fail_generic)
    }
}
