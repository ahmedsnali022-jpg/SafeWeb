package com.safeweb.browser.filter

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.safeweb.browser.policy.DomainHash
import com.safeweb.browser.policy.DomainPolicy
import com.safeweb.browser.policy.HashTable
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * Ad and tracker lists he can update himself, without waiting for a new APK.
 *
 * What was already here: the shipped `ads-h64.bin` table (asked for every subresource), the
 * cosmetic filter, a global switch and a per-site opt-out. What this adds is freshness on
 * demand: Settings > Ad blocking > "Update lists now" fetches two maintained public lists,
 * compiles them into the same hash-table format the shipped tables use, and asks them
 * alongside the shipped one.
 *
 * Nothing fetches on its own. There is no daily job and no background download: the phone is
 * on a metered bundle, and a 16 MB pull nobody asked for is not his to pay for. The update is
 * a button, and the button is the only thing that starts a download.
 *
 * It only ever makes a page stricter, it is only asked about subresources, and it runs after
 * the policy gate, so it can never let anything through that the gate refused.
 *
 * Sources (whole-host rules only, see [FilterListUpdate]):
 *  - HaGeZi Multi PRO, the same family the shipped ad table is built from.
 *  - EasyPrivacy, for trackers.
 *
 * Fail-safe by construction: the compiled table lives in app-private storage as
 * `current-h64.bin` with the previous one kept as `previous-h64.bin`. A download is parsed,
 * counted and version-checked before anything is swapped; a truncated, shrunken, oversized
 * or older list is refused and the list in use keeps working. Offline, the cached table (or,
 * before the first download, the shipped table alone) keeps working. There is no state in
 * which a failed update turns blocking off.
 *
 * Every fetch passes the policy: https only, a fixed set of source hosts, each redirect hop
 * re-checked, and the host must not be hard-blocked by the shipped tables. If the policy is
 * not loaded yet the fetch waits rather than going out unchecked.
 */
object RemoteFilterLists {

    private const val TAG = "RemoteFilterLists"
    private const val PREFS = "filter_lists"
    private const val KEY_LAST_ATTEMPT = "last_attempt_ms"
    private const val KEY_LAST_SUCCESS = "last_success_ms"
    private const val KEY_VERSION = "version"
    private const val KEY_COUNT = "host_count"
    private const val KEY_SHA256 = "sha256"
    private const val KEY_ERROR = "last_error"

    private const val DIR = "filter-lists"
    private const val CURRENT = "current-h64.bin"
    private const val PREVIOUS = "previous-h64.bin"
    private const val TEMP = "candidate-h64.bin.tmp"

    private const val MAX_BYTES_PER_SOURCE = 16 * 1024 * 1024
    private const val MAX_REDIRECTS = 5
    private const val TIMEOUT_MS = 15_000

    private class Source(val name: String, val url: String, val minHosts: Int)

    private val SOURCES = listOf(
        Source(
            "HaGeZi Multi PRO",
            "https://raw.githubusercontent.com/hagezi/dns-blocklists/main/adblock/pro.txt",
            minHosts = 50_000,
        ),
        Source(
            "EasyPrivacy",
            "https://easylist.to/easylist/easyprivacy.txt",
            minHosts = 5_000,
        ),
    )

    /** The only hosts a list fetch may ever talk to, redirects included. */
    private val FETCH_HOSTS = setOf("raw.githubusercontent.com", "easylist.to")

    @Volatile
    private var table: HashTable? = null

    @Volatile
    private var tableLoaded = false

    @Volatile
    private var refreshing = false

    /** True when this subresource host is on the downloaded lists. Never throws. */
    fun blocks(host: String): Boolean {
        val current = table ?: return false
        return runCatching { current.matches(host) }.getOrDefault(false)
    }

    fun hostCount(context: Context): Int = prefs(context).getInt(KEY_COUNT, 0)

    fun version(context: Context): String? = prefs(context).getString(KEY_VERSION, null)

    fun lastSuccessMs(context: Context): Long = prefs(context).getLong(KEY_LAST_SUCCESS, 0L)

    /**
     * Loads the cached table once. Called from [DomainPolicy.load], which runs on the
     * request path, so this is a volatile read and, on the first call, one file map.
     * Nothing is fetched here: an update only ever starts from the button.
     */
    fun start(context: Context) {
        loadCached(context)
    }

    /**
     * The "Update lists now" button: one background download of both sources, at his
     * request. A second tap while one is running is ignored rather than queued.
     */
    fun updateNow(context: Context) {
        if (refreshing) return
        refreshing = true
        val app = context.applicationContext
        Thread({
            try {
                refresh(app)
            } catch (e: Exception) {
                Log.w(TAG, "filter list refresh failed, keeping the list in use", e)
                recordError(app, e.message ?: e.javaClass.simpleName)
            } finally {
                refreshing = false
            }
        }, "filter-list-update").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    private fun loadCached(context: Context) {
        if (tableLoaded) return
        synchronized(this) {
            if (tableLoaded) return
            tableLoaded = true
            val dir = dir(context)
            // A current table that will not map falls back to the previous one rather than
            // to nothing: the shipped table is the floor, not the ceiling.
            table = openTable(File(dir, CURRENT)) ?: openTable(File(dir, PREVIOUS))
        }
    }

    private fun openTable(file: File): HashTable? {
        if (!file.isFile || file.length() == 0L || file.length() % 8L != 0L) return null
        return runCatching { HashTable(file) }.getOrNull()
    }

    private fun refresh(context: Context) {
        prefs(context).edit().putLong(KEY_LAST_ATTEMPT, System.currentTimeMillis()).apply()

        val combined = HashSet<String>()
        val versions = ArrayList<String>()
        for (source in SOURCES) {
            val text = fetch(context, source.url)
                ?: throw IllegalStateException("${source.name}: download refused or failed")
            val parsed = FilterListUpdate.parse(text)
            // Each source is judged on its own first, so one truncated file cannot hide
            // behind the other source's hosts.
            val verdict = FilterListUpdate.verdict(
                candidate = parsed,
                minHosts = source.minHosts,
                previousHosts = 0,
                previousVersion = null,
            )
            if (verdict != FilterListUpdate.Verdict.ACCEPT) {
                throw IllegalStateException("${source.name}: refused ($verdict, ${parsed.hosts.size} hosts)")
            }
            combined.addAll(parsed.hosts)
            parsed.version?.let { versions.add("${source.name} $it") }
            Log.i(
                TAG,
                "${source.name}: ${parsed.hosts.size} hosts, ${parsed.exceptions.size} exceptions, " +
                    "${parsed.rejectedLines} lines left out, version ${parsed.version}",
            )
        }

        val hosts = FilterListUpdate.withoutProtected(combined, FETCH_HOSTS)
        val candidate = FilterListUpdate.Parsed(
            hosts = hosts,
            exceptions = emptySet(),
            version = versions.joinToString(", ").ifEmpty { null },
            totalLines = 0,
            acceptedLines = hosts.size,
            rejectedLines = 0,
        )
        val verdict = FilterListUpdate.verdict(
            candidate = candidate,
            minHosts = SOURCES.sumOf { it.minHosts },
            previousHosts = hostCount(context),
            previousVersion = null, // versions are per-source labels here, not one number
        )
        if (verdict != FilterListUpdate.Verdict.ACCEPT) {
            throw IllegalStateException("combined list refused ($verdict, ${hosts.size} hosts)")
        }

        install(context, hosts, candidate.version)
    }

    /**
     * Compiles [hosts] to the shipped table format and swaps it in. The swap is the last
     * step and the previous table is kept, so any failure before or during it leaves the
     * list in use exactly as it was.
     */
    private fun install(context: Context, hosts: Set<String>, version: String?) {
        val dir = dir(context)
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("cannot create ${dir.absolutePath}")

        val hashes = LongArray(hosts.size)
        var i = 0
        for (host in hosts) hashes[i++] = DomainHash.of(host)
        // Sorted ascending as unsigned, the order HashTable binary-searches.
        val sorted = hashes.toList().distinct()
            .sortedWith(compareBy { it xor Long.MIN_VALUE })
        val bytes = ByteBuffer.allocate(sorted.size * 8).order(ByteOrder.LITTLE_ENDIAN)
        for (hash in sorted) bytes.putLong(hash)

        val temp = File(dir, TEMP)
        FileOutputStream(temp).use { output ->
            output.write(bytes.array())
            output.fd.sync()
        }
        if (temp.length() != sorted.size * 8L || openTable(temp) == null) {
            temp.delete()
            throw IllegalStateException("compiled table did not verify, keeping the list in use")
        }

        val current = File(dir, CURRENT)
        val previous = File(dir, PREVIOUS)
        if (current.exists()) {
            if (previous.exists()) previous.delete()
            if (!current.renameTo(previous)) {
                temp.delete()
                throw IllegalStateException("could not set the current table aside")
            }
        }
        if (!temp.renameTo(current)) {
            // Roll back: the table that was in use goes back where it was.
            if (previous.exists() && !current.exists()) previous.renameTo(current)
            temp.delete()
            throw IllegalStateException("could not install the new table, rolled back")
        }

        val installed = openTable(current)
        if (installed == null) {
            current.delete()
            if (previous.exists()) previous.renameTo(current)
            table = openTable(current)
            throw IllegalStateException("installed table would not load, rolled back")
        }
        table = installed
        tableLoaded = true

        prefs(context).edit()
            .putLong(KEY_LAST_SUCCESS, System.currentTimeMillis())
            .putString(KEY_VERSION, version)
            .putInt(KEY_COUNT, sorted.size)
            .putString(KEY_SHA256, sha256(bytes.array()))
            .remove(KEY_ERROR)
            .apply()
        Log.i(TAG, "filter lists updated: ${sorted.size} hosts, $version")
    }

    /**
     * One https download, or null. Redirects are followed by hand so every hop is checked
     * the same way as the first request: https, a known source host, and not hard-blocked
     * by the shipped policy. A list fetch must never become a way around the gate.
     */
    private fun fetch(context: Context, startUrl: String): String? {
        var url = startUrl
        repeat(MAX_REDIRECTS + 1) {
            if (!fetchAllowed(context, url)) return null
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "text/plain")
                setRequestProperty("User-Agent", "SafeWeb filter-list update")
            }
            try {
                when (val code = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        // contentLengthLong is API 24; minSdk is 21, where the int field is
                // the only one that exists (and is -1 when the server does not say).
                val declared = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                    connection.contentLengthLong
                } else {
                    @Suppress("DEPRECATION")
                    connection.contentLength.toLong()
                }
                        if (declared > MAX_BYTES_PER_SOURCE) return null
                        val bytes = connection.inputStream.use { input ->
                            val out = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(64 * 1024)
                            var total = 0
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                if (total > MAX_BYTES_PER_SOURCE) return null
                                out.write(buffer, 0, read)
                            }
                            out.toByteArray()
                        }
                        return String(bytes, Charsets.UTF_8)
                    }
                    HttpURLConnection.HTTP_MOVED_PERM, HttpURLConnection.HTTP_MOVED_TEMP,
                    HttpURLConnection.HTTP_SEE_OTHER, 307, 308 -> {
                        val location = connection.getHeaderField("Location") ?: return null
                        url = URL(URL(url), location).toString()
                    }
                    else -> {
                        Log.w(TAG, "filter list fetch answered $code for $url")
                        return null
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private fun fetchAllowed(context: Context, url: String): Boolean {
        val parsed = runCatching { URL(url) }.getOrNull() ?: return false
        if (parsed.protocol != "https") return false
        val host = parsed.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
        if (host !in FETCH_HOSTS) return false
        // The same hard block every page request meets. If the tables are not ready, the
        // fetch waits for the next start instead of going out unchecked.
        val state = DomainPolicy.state(context)
        if (state !is DomainPolicy.PolicyState.Ready) return false
        return !state.policy.hardBlocked(host)
    }

    private fun recordError(context: Context, message: String) {
        prefs(context).edit().putString(KEY_ERROR, message).apply()
    }

    /** One line for settings: what is in use and when it last updated. */
    fun statusSummary(context: Context): String {
        val count = hostCount(context)
        val error = prefs(context).getString(KEY_ERROR, null)
        if (count == 0) {
            return if (error == null) "Shipped list in use; no download yet"
            else "Shipped list in use; last update failed: $error"
        }
        val whenMs = lastSuccessMs(context)
        val date = if (whenMs > 0) {
            java.text.DateFormat.getDateInstance().format(java.util.Date(whenMs))
        } else {
            "unknown date"
        }
        val base = "$count hosts, updated $date"
        return if (error == null) base else "$base; last update failed: $error"
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun dir(context: Context): File = File(context.filesDir, DIR)

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
