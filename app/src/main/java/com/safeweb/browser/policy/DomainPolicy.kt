package com.safeweb.browser.policy

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Holds the one [BrowserPolicy] instance for the process.
 *
 * The tables ship in assets/policy/ next to classes.json, which says which file plays
 * which role. Nothing here assumes a file name: a rebuilt table can add a class or move
 * one, and only classes.json changes.
 *
 * The tables are copied once into app-private storage so they can be memory-mapped. The
 * copy lives in a directory named after the version in classes.json, so an update can
 * never run on the previous build's files: a new version means a new directory and a
 * fresh copy, whatever the file sizes are. Old versions are deleted once the new copy is
 * in place. A downgrade installs its own older version directory, so the app runs the
 * tables that came with the build that is actually installed.
 *
 * Failure is not silent: if the tables cannot be loaded, [state] is [PolicyState.Failed]
 * and the browser shows a policy-error page instead of the web. It never falls back to
 * "no policy", because that would quietly turn the blocking off.
 */
object DomainPolicy {

    private const val TAG = "DomainPolicy"
    private const val ASSET_DIR = "policy"
    private const val CLASSES = "classes.json"

    const val HARD_BLOCK = "hard-block-h64.bin"
    const val ALLOWLIST = "safe-domains-h64.bin"
    const val SHARED_HOSTING = "shared-hosting-h64.bin"
    const val ESSENTIALS = "essentials-h64.bin"
    /** The known-sites table: what opens by default. Built by tools/build-known.py. */
    const val KNOWN = "known-h64.bin"
    const val ARAB_CCTL = "arab-cctl-h64.bin"
    const val NAME_RULE_ALLOW = "name-rule-allow-h64.bin"
    const val ADULT_NAME_TERMS = "adult-name-terms.txt"
    const val ADS = "ads-h64.bin"

    /** Platforms that host unmoderated adult content: read by the policy, not a class. */
    const val ADULT_PLATFORM = "adult-platform-h64.bin"

    /** Dating and hookup services: their own class, read by the policy. */
    const val DATING = "dating-h64.bin"

    /** Random chat and video roulette: their own class, read by the policy. */
    const val RANDOM_CHAT = "random-chat-h64.bin"

    /** Which table is which class, straight out of the shipped data. */
    class Classes(
        val noException: List<String>,
        val allow: String,
        val essentials: String,
        val known: String,
        val sharedHosting: String,
        val arabCctl: String,
        val nameRuleAllow: String,
        /** Empty until the split data ships. A missing tier must not stop the policy loading. */
        val adultSuspect: List<String>,
        val version: String,
    ) {
        fun all(): List<String> =
            (noException + allow + essentials + known + sharedHosting + arabCctl + nameRuleAllow + adultSuspect)
                .distinct()
    }

    sealed class PolicyState {
        class Ready(val policy: BrowserPolicy, val classes: Classes) : PolicyState()
        class Failed(val reason: String) : PolicyState()
        object Loading : PolicyState()
    }

    @Volatile
    private var current: PolicyState = PolicyState.Loading

    @Volatile
    private var stamp: String = "unloaded"

    @Synchronized
    fun load(context: Context): PolicyState {
        // The vetted-namespace list is read here so the kind rule has it before the first page.
        SiteKindRule.load(context)
        CosmeticFilter.load(context)
        com.safeweb.browser.filter.AdBlock.load(context)
        // The downloaded ad/tracker lists: the cached table is mapped here, and nothing is
        // fetched — an update only starts from the button in Ad blocking settings. When one
        // does run it waits for this policy to be Ready, so it never goes out unchecked, and
        // a failed update leaves the list in use untouched.
        com.safeweb.browser.filter.RemoteFilterLists.start(context)
        val existing = current
        if (existing is PolicyState.Ready) return existing
        if (existing is PolicyState.Failed) return existing

        return try {
            val classes = readClasses(context)
            val dir = versionDir(context, classes)
            // The ad table is read by the policy but is not one of the classes in classes.json,
            // so it has to be named here. It was missing from this list, which meant the policy
            // asked for a file nothing had copied and every page hit the error page.
            val needed = (classes.all() + ADS + ADULT_PLATFORM + DATING + RANDOM_CHAT).distinct()
            for (name in needed) install(context, dir, name)
            val missing = needed.filterNot { File(dir, it).isFile }
            if (missing.isNotEmpty()) {
                throw IOException("policy files missing after install: ${missing.joinToString()}")
            }
            pruneOlderVersions(dir)
            val policy = BrowserPolicy(
                noExceptionFiles = classes.noException.map { File(dir, it) },
                allowFile = File(dir, classes.allow),
                sharedHostingFile = File(dir, classes.sharedHosting),
                essentialsFile = File(dir, classes.essentials),
                knownFile = File(dir, classes.known),
                arabCctlFile = File(dir, classes.arabCctl),
                nameRuleAllowFile = File(dir, classes.nameRuleAllow),
                adultSuspectFile = classes.adultSuspect.firstOrNull()?.let { File(dir, it) },
                adsFile = File(dir, ADS),
                adultPlatformFile = File(dir, ADULT_PLATFORM),
                datingFile = File(dir, DATING),
                randomChatFile = File(dir, RANDOM_CHAT),
                adultNameTerms = readTerms(context),
            )
            stamp = classes.version
            Log.i(TAG, "policy loaded: allow=${policy.allowCount} noException=${policy.hardBlockCount} " +
                    "shared=${policy.sharedHostingCount} essentials=${policy.essentialsCount}")
            PolicyState.Ready(policy, classes).also { current = it }
        } catch (e: Exception) {
            Log.e(TAG, "policy failed to load", e)
            PolicyState.Failed(e.message ?: e.javaClass.simpleName).also { current = it }
        }
    }

    fun state(context: Context): PolicyState = load(context)

    /** Build stamp of the shipped tables, for the settings screen and the block page. */
    fun stamp(): String = stamp

    private fun readClasses(context: Context): Classes {
        val text = context.assets.open("$ASSET_DIR/$CLASSES").bufferedReader().use { it.readText() }
        val json = JSONObject(text)

        fun list(key: String, fallback: String): List<String> {
            val array = json.optJSONArray(key) ?: return listOf(fallback)
            val out = ArrayList<String>(array.length())
            for (i in 0 until array.length()) {
                val name = array.optString(i)
                if (name.isNotBlank()) out.add(name)
            }
            return if (out.isEmpty()) listOf(fallback) else out
        }

        return Classes(
            noException = list("noException", HARD_BLOCK),
            allow = list("allow", ALLOWLIST).first(),
            essentials = list("essentials", ESSENTIALS).first(),
            known = list("known", KNOWN).first(),
            sharedHosting = list("sharedHosting", SHARED_HOSTING).first(),
            arabCctl = list("arabCctl", ARAB_CCTL).first(),
            nameRuleAllow = list("nameRuleAllow", NAME_RULE_ALLOW).first(),
            adultSuspect = run {
                val array = json.optJSONArray("adultSuspect")
                val out = ArrayList<String>()
                if (array != null) for (i in 0 until array.length()) {
                    val name = array.optString(i)
                    if (name.isNotBlank()) out.add(name)
                }
                out
            },
            version = json.optString("version", "unknown"),
        )
    }

    /** The adult name rule terms ship as plain text next to the tables. */
    private fun readTerms(context: Context): List<String> =
        context.assets.open("$ASSET_DIR/$ADULT_NAME_TERMS").bufferedReader().useLines { lines ->
            lines.map { it.trim().lowercase() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .toList()
        }

    /**
     * The directory the tables live in: one per shipped version. Anything but a letter,
     * digit, dot, dash or underscore is dropped, so a version string can never escape the
     * policy directory.
     */
    private fun versionDir(context: Context, classes: Classes): File {
        val version = classes.version
            .filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
            .ifEmpty { "unversioned" }
        val dir = File(File(context.filesDir, "policy"), version)
        if (!dir.exists() && !dir.mkdirs()) throw IOException("cannot create ${dir.absolutePath}")
        return dir
    }

    /** After a successful copy the previous version's directory is dead weight. */
    private fun pruneOlderVersions(keep: File) {
        val root = keep.parentFile ?: return
        root.listFiles()?.forEach { entry ->
            if (entry.absolutePath == keep.absolutePath) return@forEach
            try {
                if (entry.isDirectory) entry.deleteRecursively() else entry.delete()
            } catch (e: Exception) {
                Log.w(TAG, "could not remove ${entry.name}", e)
            }
        }
    }

    private fun install(context: Context, dir: File, name: String) {
        val assetLength = context.assets.openFd("$ASSET_DIR/$name").use { it.length }
        val target = File(dir, name)
        if (target.exists() && target.length() == assetLength) return

        val temp = File(dir, "$name.tmp")
        context.assets.open("$ASSET_DIR/$name").use { input ->
            FileOutputStream(temp).use { output ->
                input.copyTo(output, 64 * 1024)
                output.fd.sync()
            }
        }
        if (temp.length() != assetLength) {
            temp.delete()
            throw IOException("$name copied short: ${temp.length()} != $assetLength")
        }
        if (target.exists() && !target.delete()) throw IOException("cannot replace $name")
        if (!temp.renameTo(target)) throw IOException("cannot rename $name into place")
    }
}
