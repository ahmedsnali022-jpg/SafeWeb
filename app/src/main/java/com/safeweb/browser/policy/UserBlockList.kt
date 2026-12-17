package com.safeweb.browser.policy

import android.content.Context
import android.util.Log
import okhttp3.HttpUrl
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Sites he shut himself, from the shield in the address field.
 *
 * This is his list, not a shipped table: a plain text file in app storage, one domain per
 * line with the date he blocked it, so an app update cannot erase it and he can read it.
 * It is consulted before the shipped tables, so it wins over the allowlist and over
 * essentials, and it is checked at the hard-block point so a blocked host is refused as a
 * page and as a subresource alike.
 *
 * What is stored is the registrable domain, not the host he happened to be on: blocking
 * ads.example.com blocks example.com, and with it every sibling. [add] returns the domain
 * it actually wrote so the confirmation can name it before he agrees.
 *
 * Nothing shows this list and nothing can take a block off it: he asked for the sites he
 * closed to be invisible, and for there to be no list that could open one again. The file is
 * still read at the hard-block point, so every entry still holds.
 *
 * A file that cannot be read, or a line that makes no sense, must not take the rest of the
 * blocking down with it: every readable line still applies, and [problems] carries the rest so
 * a failure is recorded rather than swallowed.
 */
class UserBlockList private constructor(private val file: File, private val context: Context) {

    class Entry(val domain: String, val added: String)

    private val entries = ArrayList<Entry>()
    private val hashes = HashSet<Long>()

    /** Lines that were skipped, as they were read, so the screen can show them. */
    private val problems = ArrayList<String>()

    private var loaded = false

    @Synchronized
    fun load() {
        entries.clear()
        hashes.clear()
        problems.clear()
        loaded = true
        if (!file.exists()) return
        val text = try {
            file.readText()
        } catch (e: Exception) {
            Log.e(TAG, "user block list unreadable", e)
            problems.add("تعذر قراءة قائمة الحجب اليدوية: ${e.javaClass.simpleName}")
            return
        }
        text.lineSequence().forEachIndexed { index, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val parts = line.split('\t')
            val domain = parts.getOrNull(0)?.trim()?.lowercase()?.trimEnd('.') ?: ""
            if (!isDomain(domain)) {
                Log.w(TAG, "user block line ${index + 1} skipped")
                problems.add("سطر ${index + 1} مش مفهوم واتجاهل: ${line.take(60)}")
                return@forEachIndexed
            }
            if (hashes.add(fnv(domain))) {
                entries.add(Entry(domain, parts.getOrNull(1)?.trim() ?: ""))
            }
        }
    }

    /** True when this host, or any domain it sits under, is on his list. */
    @Synchronized
    fun blocks(host: String): Boolean {
        if (!loaded) load()
        if (hashes.isEmpty()) return false
        val clean = host.lowercase().trimEnd('.')
        if (clean.isEmpty()) return false
        if (hashes.contains(fnv(clean))) return true
        val labels = clean.split('.')
        for (i in 1 until labels.size) {
            if (hashes.contains(fnv(labels.subList(i, labels.size).joinToString(".")))) return true
        }
        return false
    }

    @Synchronized
    fun entries(): List<Entry> {
        if (!loaded) load()
        return entries.toList()
    }

    @Synchronized
    fun problems(): List<String> {
        if (!loaded) load()
        return problems.toList()
    }

    /**
     * Blocks the site this URL belongs to and returns the domain that was written, so the
     * caller can tell him exactly what it is about to cost before he confirms.
     */
    @Synchronized
    fun add(url: String): String? {
        val domain = domainOf(url) ?: return null
        if (!loaded) load()
        if (!hashes.contains(fnv(domain))) {
            val added = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            entries.add(Entry(domain, added))
            hashes.add(fnv(domain))
            write()
        }
        return domain
    }

    private fun write() {
        val body = StringBuilder()
        body.append("# SafeWeb: sites blocked by hand from the shield. One domain per line.\n")
        entries.forEach { body.append(it.domain).append('\t').append(it.added).append('\n') }
        val temp = File(file.parentFile, file.name + ".tmp")
        try {
            temp.writeText(body.toString())
            if (!temp.renameTo(file)) {
                file.writeText(body.toString())
                temp.delete()
            }
        } catch (e: Exception) {
            Log.e(TAG, "user block list not written", e)
            problems.add("تعذر حفظ قائمة الحجب اليدوية: ${e.javaClass.simpleName}")
        }
        // His own blocks are part of the state the copies carry, so a data clear does not
        // quietly reopen a site he closed.
        StateVault.requestSave(context)
    }

    companion object {
        private const val TAG = "UserBlockList"
        private const val FILE_NAME = "user-blocks.txt"

        @Volatile
        private var instance: UserBlockList? = null

        fun get(context: Context): UserBlockList {
            instance?.let { return it }
            synchronized(UserBlockList::class.java) {
                instance?.let { return it }
                val list = UserBlockList(File(context.applicationContext.filesDir, FILE_NAME), context.applicationContext)
                list.load()
                instance = list
                return list
            }
        }

        /**
         * The registrable domain of a URL: ads.example.com becomes example.com. A bare IP, or
         * a host that is itself a public suffix, has no registrable domain, and the exact
         * host is blocked instead, which is the narrowest thing that still does something.
         */
        fun domainOf(url: String): String? {
            // HttpUrl.parse rather than the Kotlin extension: the extension lives in okhttp's
            // Kotlin module, which is not on this module's compile classpath.
            // The host comes from Android's parser and only the registrable domain from
            // okhttp: HttpUrl.host is not reachable from Kotlin on this okhttp version.
            val host = android.net.Uri.parse(url).host?.lowercase() ?: return null
            val top = HttpUrl.parse(url)?.topPrivateDomain()?.lowercase()
            val domain = if (!top.isNullOrEmpty() && top != host && host.endsWith("." + top)) top else host
            return if (isDomain(domain)) domain else null
        }

        private fun isDomain(value: String): Boolean {
            if (value.isEmpty() || value.length > 253) return false
            if (value.startsWith('.') || value.endsWith('.')) return false
            if (!value.contains('.')) return false
            return value.split('.').all { label ->
                label.isNotEmpty() && label.length <= 63 &&
                    label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                    label.all { it.isLetterOrDigit() || it == '-' }
            } || value.all { it.isDigit() || it == '.' }
        }

        /** Same hash as the shipped tables: FNV-1a 64 over the lowercased domain. */
        private fun fnv(value: String): Long {
            var hash = -0x340d631b7bdddcdbL
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                hash = hash xor (byte.toLong() and 0xFF)
                hash *= 0x100000001b3L
            }
            return hash
        }
    }
}
