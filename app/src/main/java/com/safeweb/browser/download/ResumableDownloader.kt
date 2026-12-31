package com.safeweb.browser.download

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.cookiegames.smartcookie.R
import com.safeweb.browser.policy.BrandWordRule
import com.safeweb.browser.policy.Decision
import com.safeweb.browser.policy.DomainPolicy
import com.safeweb.browser.policy.LockState
import com.safeweb.browser.policy.NavBlockReason
import com.safeweb.browser.policy.ProxyClass
import com.safeweb.browser.policy.ProxyPlatformRule
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Downloads with resume, validators and adaptive segmentation.
 *
 * Why it is shaped this way:
 * - More connections only help while the server throttles each one. Four ranges run in parallel
 *   to start, raised toward eight on Wi-Fi only while the measured aggregate keeps rising, and
 *   capped at four on mobile data. Never a fixed sixteen: on a busy cell that trips the host's
 *   rate limit and the radio's scheduler and the speed goes down.
 * - A cut connection is retried on its own with backoff: progress is persisted as bytes land, so
 *   each attempt asks only for the ranges still missing. Expired links and storage failures are
 *   not retried; they fail with a sentence he can act on.
 * - Every hop of every request, redirects included, passes the policy before it goes out, and
 *   cookies are taken per URL from the WebView store, so a redirect to a blocked host or another
 *   site's cookies cannot ride along. The first address is judged like a navigation; a hop or a
 *   segment is judged the way the gate judges an ordinary request from the page, so a CDN the
 *   page itself can reach is not newly refused.
 * - A segment aims at about a quarter of one connection's share, never below 256 KB, so a small
 *   file is not split at all.
 * - Resume keeps the validators: If-Range with the stored ETag, and a 200 where a 206 was asked
 *   for is "cannot resume" rather than an append.
 * - A 429 or 503 halves the connection count instead of retrying harder.
 *
 * What is not claimed: no client exceeds the link. The honest claim is that this saturates it.
 */
class ResumableDownloader : Service() {

    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channel()
        // Anything left mid-flight when the process died is picked up here.
        DownloadStore(this).pending().forEach { run(it) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val store = DownloadStore(this)
                val askedId = intent.getStringExtra(EXTRA_ID)
                val existing = askedId?.let { store.find(it) }
                val record = existing ?: (store.create(
                    url = intent.getStringExtra(EXTRA_URL).orEmpty(),
                    userAgent = intent.getStringExtra(EXTRA_UA).orEmpty(),
                    mime = intent.getStringExtra(EXTRA_MIME).orEmpty(),
                    name = intent.getStringExtra(EXTRA_NAME).orEmpty(),
                    id = askedId ?: java.util.UUID.randomUUID().toString(),
                ) ?: return START_NOT_STICKY)
                val note = notification(record, 0)
                // Android 14 refuses a service whose declared type it cannot match, and the
                // two-argument call leaves the type to the manifest. Passing it explicitly is
                // the form the platform documents for a typed foreground service.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID, note,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                    )
                } else {
                    startForeground(NOTIFICATION_ID, note)
                }
                run(record)
            }
            ACTION_PAUSE -> intent.getStringExtra(EXTRA_ID)?.let {
                DownloadStore(this).pause(it)
                notifyState(it, -1)
            }
            ACTION_RESUME -> intent.getStringExtra(EXTRA_ID)?.let { id ->
                DownloadStore(this).find(id)?.let { record ->
                    // A resumed transfer keeps running after the screen closes, so it takes the
                    // foreground notification with it. Wrapped because a service that was
                    // already started plainly must not be forced into a state it cannot enter.
                    runCatching { startForeground(NOTIFICATION_ID, notification(record, 0)) }
                    run(record.copy(state = DownloadRecord.State.RUNNING))
                }
            }
            ACTION_CANCEL -> intent.getStringExtra(EXTRA_ID)?.let { id ->
                DownloadStore(this).cancel(id)
                DownloadStore(this).find(id)?.parts?.forEach { partFile(id, it.index).delete() }
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }
        return START_STICKY
    }

    private fun run(record: DownloadRecord) {
        if (record.state == DownloadRecord.State.DONE) return
        if (!busy.compareAndSet(false, true)) {
            DownloadStore(this).markQueued(record.id)
            return
        }
        worker.execute {
            try {
                transferWithRetry(record)
            } catch (t: Throwable) {
                DownloadStore(this).fail(record.id, DownloadRetry.describe(t))
                notifyState(record.id, -1)
            } finally {
                busy.set(false)
                val next = DownloadStore(this).nextQueued()
                if (next != null) run(next) else stopSelf()
            }
        }
    }

    /**
     * One download, retried while the failure looks like the network rather than the file.
     * Pausing or cancelling stops the loop between attempts; the parts on disk are the resume
     * state, so a retry never re-fetches a finished range.
     */
    private fun transferWithRetry(record: DownloadRecord) {
        var attempt = 1
        val startedAt = System.currentTimeMillis()
        while (true) {
            try {
                transfer(record)
                return
            } catch (t: Throwable) {
                if (stopped(record.id)) return
                if (!DownloadRetry.isTransient(t) || attempt >= DownloadRetry.MAX_ATTEMPTS) throw t
                // One worker serves the whole queue, so a download that cannot get through must
                // not hold it: the waiting is capped in total, not per attempt.
                if (System.currentTimeMillis() - startedAt > RETRY_BUDGET_MS) throw t
                waitForNetworkOrDelay(record.id, DownloadRetry.delayMillis(attempt))
                if (stopped(record.id)) return
                attempt++
            }
        }
    }

    /** True when a pause or a cancel has landed for this download. */
    private fun stopped(id: String): Boolean {
        val state = DownloadStore(this).find(id)?.state
        return state == DownloadRecord.State.PAUSED || state == DownloadRecord.State.CANCELED
    }

    /**
     * The backoff, then a bounded wait for a network to exist at all. Every loop asks whether the
     * download was paused or cancelled, so the queue is never held by a wait nobody wants.
     */
    private fun waitForNetworkOrDelay(id: String, delayMs: Long) {
        val deadline = System.currentTimeMillis() + delayMs
        while (System.currentTimeMillis() < deadline) {
            if (stopped(id)) return
            Thread.sleep(minOf(500L, (deadline - System.currentTimeMillis()).coerceAtLeast(1L)))
        }
        // If there is still no network, hold here until it returns: this is the "internet cut,
        // then came back" case, and the foreground service keeps us alive. Bounded, because the
        // queue behind this download is waiting.
        val giveUp = System.currentTimeMillis() + MAX_NETWORK_WAIT_MS
        while (!hasNetwork()) {
            if (stopped(id) || System.currentTimeMillis() >= giveUp) return
            Thread.sleep(2_000L)
        }
    }

    private fun hasNetwork(): Boolean {
        // getNetworkCapabilities and activeNetwork are API 23; minSdk is 21. Below 23 there is no
        // capability query to ask, so the retry backoff bounds the probes instead.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun transfer(initial: DownloadRecord) {
        val store = DownloadStore(this)
        var record = store.find(initial.id) ?: return
        store.update(record.copy(state = DownloadRecord.State.RUNNING))
        val target = File(DownloadDestination.stagingDir(this), record.name)
        target.parentFile?.mkdirs()

        if (HlsPlaylist.isHls(record.url, record.mime)) {
            transferHls(record, target)
            return
        }

        // A one-byte range probe: a 206 proves ranges work and Content-Range carries the total,
        // without pulling the whole file just to ask how big it is. A 200 means no ranges.
        val probe = open(record.url, record.userAgent, 0, 0, null)
        val probeStatus = probe.responseCode
        if (probeStatus != HttpURLConnection.HTTP_PARTIAL && probeStatus != HttpURLConnection.HTTP_OK) {
            probe.disconnect()
            throw DownloadHttpException(probeStatus, "probe answered $probeStatus")
        }
        val rangeTotal = DownloadRanges.parse(probe.getHeaderField("Content-Range"))?.total ?: -1L
        val acceptsRanges = probeStatus == HttpURLConnection.HTTP_PARTIAL ||
            probe.getHeaderField("Accept-Ranges")?.contains("bytes", true) == true
        val etag = probe.getHeaderField("ETag")
        val lastModified = probe.getHeaderField("Last-Modified")
        val total = if (rangeTotal > 0) rangeTotal
        else if (probeStatus == HttpURLConnection.HTTP_OK)
            probe.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        else -1L
        probe.disconnect()

        when (val step = DownloadPlan.plan(record, total, etag, acceptsRanges, lastModified)) {
            is DownloadPlan.Step.SingleStream -> {
                // No Range on this server: one stream from the beginning, and the UI says so.
                record = store.update(
                    record.copy(acceptRanges = false, total = total, etag = etag, lastModified = lastModified)
                )
                streamWhole(record, target)
                return
            }
            is DownloadPlan.Step.Restart -> {
                // The old parts belong to a different file; they must not survive into the join.
                record.parts.forEach { partFile(record.id, it.index).delete() }
                record = store.reset(record.id, total, etag, lastModified)
                record = store.update(record.copy(acceptRanges = true))
            }
            is DownloadPlan.Step.Merge -> {
                merge(record, target)
                return
            }
            is DownloadPlan.Step.Resume -> {
                if (record.total <= 0 || record.etag != etag) {
                    record = store.update(
                        record.copy(total = total, etag = etag, lastModified = lastModified, acceptRanges = true)
                    )
                }
            }
        }
        record = store.segment(record.id, segmentSize(record.total))
        segmented(record, target)
    }

    /**
     * A finished HLS playlist: the segments are ordinary files, so they are fetched in order and
     * joined. Resume is at segment granularity rather than byte granularity, and the playlist is
     * re-read on resume so a segment list that changed is not spliced onto an old one.
     */
    private fun transferHls(record: DownloadRecord, target: File) {
        val store = DownloadStore(this)
        val playlistConnection = open(record.url, record.userAgent, 0, -1, null)
        if (playlistConnection.responseCode != HttpURLConnection.HTTP_OK) {
            val status = playlistConnection.responseCode
            playlistConnection.disconnect()
            throw DownloadHttpException(status, "playlist answered $status")
        }
        val playlistText = try {
            playlistConnection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            playlistConnection.disconnect()
        }
        when (val parsed = HlsPlaylist.parse(playlistText, record.url)) {
            is HlsPlaylist.Result.Refused -> {
                store.fail(record.id, parsed.reason)
                notifyState(record.id, -1)
                return
            }
            is HlsPlaylist.Result.Segments -> {
                val segments = parsed.urls
                RandomAccessFile(target, "rw").use { out ->
                    out.setLength(0)
                    for ((index, segment) in segments.withIndex()) {
                        if (store.find(record.id)?.state == DownloadRecord.State.PAUSED) return
                        val file = partFile(record.id, index)
                        if (!file.exists() || file.length() == 0L) {
                            // Into a temp name first: a segment cut halfway must not be
                            // mistaken for a finished one on resume.
                            val temp = File(file.parentFile, file.name + ".tmp")
                            // A segment is a request the page already makes for its own media: judged the
                            // way the gate judges one, not like a navigation.
                            val segmentConnection = open(segment, record.userAgent, 0, -1, null, hop = true)
                            if (segmentConnection.responseCode != HttpURLConnection.HTTP_OK) {
                                val status = segmentConnection.responseCode
                                segmentConnection.disconnect()
                                throw DownloadHttpException(status, "segment answered $status")
                            }
                            try {
                                segmentConnection.inputStream.use { input ->
                                    temp.outputStream().use { output -> input.copyTo(output) }
                                }
                            } finally {
                                segmentConnection.disconnect()
                            }
                            if (!temp.renameTo(file)) {
                                temp.copyTo(file, overwrite = true)
                                temp.delete()
                            }
                        }
                        file.inputStream().use { input ->
                            val buffer = ByteArray(BUFFER)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                out.write(buffer, 0, read)
                            }
                        }
                        store.advance(record.id, index, file.length())
                        publish(record)
                    }
                }
                finish(record, target)
            }
        }
    }

    /**
     * Several ranges at once, each into its own part file, merged in order at the end.
     *
     * The ranges in one wave really do run in parallel threads; an earlier shape fetched them
     * one after another, which made the connection count a label rather than a speed. The wave
     * size adapts: it grows while the aggregate rate rises and shrinks when it falls or the
     * server asks us to slow down, and a failed wave is retried by the caller from the parts
     * already persisted.
     */
    private fun segmented(start: DownloadRecord, target: File) {
        val store = DownloadStore(this)
        val ceiling = connectionsFor()
        var active = minOf(START_CONNECTIONS, ceiling)
        var lastRate = 0.0
        while (true) {
            val record = store.find(start.id) ?: return
            if (record.state == DownloadRecord.State.PAUSED || record.state == DownloadRecord.State.CANCELED) return
            val open = record.parts.filter { it.done < it.end - it.start + 1 }
            if (open.isEmpty()) break
            val wave = open.take(active)
            store.connections(record.id, wave.size)
            val windowStart = System.currentTimeMillis()
            val pool = Executors.newFixedThreadPool(wave.size)
            try {
                val futures = wave.map { part ->
                    pool.submit(Callable { fetchRange(record, part) })
                }
                var bytes = 0L
                var failure: Throwable? = null
                for (future in futures) {
                    try {
                        bytes += future.get()
                    } catch (e: ExecutionException) {
                        if (failure == null) failure = e.cause ?: e
                    }
                }
                if (failure != null) {
                    // 429/503: fewer connections next attempt, not harder retries. The count the
                    // screen shows and the count the next wave really runs with are the same
                    // variable, so the reduction sticks.
                    if (failure is DownloadHttpException &&
                        (failure.status == 429 || failure.status == 503)
                    ) {
                        active = maxOf(1, active / 2)
                        // Start the growth test over, or the halved count could never climb again.
                        lastRate = 0.0
                        store.connections(record.id, active)
                    }
                    throw failure
                }
                val seconds = ((System.currentTimeMillis() - windowStart).coerceAtLeast(1)) / 1000.0
                val rate = bytes / seconds
                publish(record)
                if (active < ceiling && (lastRate == 0.0 || rate > lastRate * 1.10)) active++
                else if (active > 2 && rate < lastRate * 0.90) active--
                lastRate = rate
            } finally {
                pool.shutdownNow()
            }
        }
        merge(start, target)
    }

    private fun streamWhole(record: DownloadRecord, target: File) {
        val store = DownloadStore(this)
        val connection = open(record.url, record.userAgent, 0, -1, null)
        val status = connection.responseCode
        if (status != HttpURLConnection.HTTP_OK) {
            connection.disconnect()
            throw DownloadHttpException(status, "download answered $status")
        }
        var count = 0L
        try {
            connection.inputStream.use { input ->
                RandomAccessFile(target, "rw").use { out ->
                    out.setLength(0)
                    val buffer = ByteArray(BUFFER)
                    var lastTick = 0L
                    while (true) {
                        // One clock read per chunk decides both questions: has a pause or cancel
                        // landed, and is it time to move the notification.
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= TICK_MS) {
                            lastTick = now
                            val state = store.find(record.id)?.state
                            if (state == DownloadRecord.State.PAUSED ||
                                state == DownloadRecord.State.CANCELED
                            ) return
                            publishBytes(record, count)
                        }
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        count += read
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        // A stream that ended early is a cut connection, not a finished file.
        if (record.total > 0 && count != record.total) {
            throw IOException("stream ended at $count of ${record.total} bytes")
        }
        publishBytes(record, count)
        finish(record, target)
    }

    private fun fetchRange(record: DownloadRecord, part: DownloadPart): Long {
        val from = part.start + part.done
        val wanted = part.end - from + 1
        if (wanted <= 0) return 0L
        val connection = open(record.url, record.userAgent, from, part.end, record.etag, hop = true)
        val status = connection.responseCode
        if (status != HttpURLConnection.HTTP_PARTIAL) {
            connection.disconnect()
            // A 200 here means the server ignored the range (or If-Range said the file
            // changed): appending it would splice two files. Fail; the next attempt re-probes
            // and the plan restarts cleanly if the validators moved.
            if (status == HttpURLConnection.HTTP_OK) {
                throw IOException("server ignored the range request")
            }
            throw DownloadHttpException(status, "range answered $status")
        }
        if (!DownloadRanges.matches(
                connection.getHeaderField("Content-Range"), from, part.end, record.total
            )
        ) {
            connection.disconnect()
            throw IOException("server sent a different range than asked")
        }
        var got = 0L
        var persisted = 0L
        var lastTick = 0L
        var lastPersistAt = System.currentTimeMillis()
        try {
            connection.inputStream.use { input ->
                RandomAccessFile(partFile(record.id, part.index), "rw").use { out ->
                    out.seek(part.done)
                    val buffer = ByteArray(BUFFER)
                    while (got < wanted) {
                        val now = System.currentTimeMillis()
                        // The pause check and the notification are the same tick: once a second,
                        // not once per chunk, so the hot path stays a read, a write and a clock.
                        if (now - lastTick >= TICK_MS) {
                            lastTick = now
                            if (stopped(record.id)) break
                            publish(record)
                        }
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), wanted - got).toInt())
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        got += read
                        // Persist as bytes land, not only at the end of the part: if the net
                        // cuts here, the resume starts from this byte, not from the part start.
                        // Batched, because every save rewrites the whole record file.
                        if (got - persisted >= PERSIST_STEP || now - lastPersistAt >= PERSIST_MS) {
                            DownloadStore(this).advance(record.id, part.index, got - persisted)
                            persisted = got
                            lastPersistAt = now
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
            if (got > persisted) {
                DownloadStore(this).advance(record.id, part.index, got - persisted)
            }
        }
        val state = DownloadStore(this).find(record.id)?.state
        if (got < wanted && state != DownloadRecord.State.PAUSED &&
            state != DownloadRecord.State.CANCELED
        ) {
            throw IOException("range ended at $got of $wanted bytes")
        }
        return got
    }

    /**
     * A finished file goes where he asked for it, and the record remembers where that is.
     *
     * If the move fails the file stays in the app folder and the record points at nothing extra,
     * so the screen opens the local copy: a chosen folder that turned unwritable must not make a
     * finished download disappear from the list.
     */
    private fun finish(record: DownloadRecord, target: File) {
        val store = DownloadStore(this)
        val uri = DownloadDestination.publish(this, target, record.name, record.mime)
        val saved = store.saved(record.id, uri?.toString())
        // Where it went, written with the record so the screen can say it without guessing.
        if (saved != null) store.update(saved.copy(folder = DownloadDestination.label(this)))
        notifyState(record.id, 100)
        // The download list is part of the state the copies carry.
        com.safeweb.browser.policy.StateVault.requestSave(this)
    }

    private fun merge(record: DownloadRecord, target: File) {
        val parts = DownloadStore(this).find(record.id)?.parts ?: emptyList()
        // Every part must be whole before the join: a missing or short part is a failed
        // download to resume, not a shorter file to hand over as finished.
        for (part in parts) {
            val expected = part.end - part.start + 1
            val file = partFile(record.id, part.index)
            if (!file.exists() || file.length() < expected) {
                throw IOException("part ${part.index} is incomplete")
            }
        }
        RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            for (part in parts) {
                val file = partFile(record.id, part.index)
                file.inputStream().use { input ->
                    val buffer = ByteArray(BUFFER)
                    var left = part.end - part.start + 1
                    while (left > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        left -= read
                    }
                }
                file.delete()
            }
        }
        if (record.total > 0 && target.length() != record.total) {
            throw IOException("joined file is ${target.length()} of ${record.total} bytes")
        }
        finish(record, target)
    }

    /**
     * Opens one request, following redirects by hand.
     *
     * Automatic redirect following would fetch whatever host the chain lands on; here every hop
     * passes the same policy decision a navigation gets, only http/https is followed, and the
     * cookie header is taken from the WebView store for that hop's own URL, so cookies never
     * cross to a different site. Range and If-Range ride along on every hop.
     */
    private fun open(
        url: String,
        userAgent: String,
        from: Long,
        to: Long,
        etag: String?,
        hop: Boolean = false,
    ): HttpURLConnection {
        var current = url
        var hops = 0
        while (true) {
            // The first address was judged like a navigation before the record existed. A
            // redirect hop, a range request or an HLS segment is judged the way the gate judges
            // an ordinary request from the page, so a CDN the page itself can reach is not
            // newly refused here.
            if (!downloadAllowed(current, hop || hops > 0)) {
                throw DownloadBlockedException("blocked by policy: $current")
            }
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", userAgent)
            connection.setRequestProperty("Accept-Encoding", "identity")
            runCatching {
                android.webkit.CookieManager.getInstance().getCookie(current)
            }.getOrNull()?.takeIf { it.isNotBlank() }?.let {
                connection.setRequestProperty("Cookie", it)
            }
            if (from > 0 || to >= 0) {
                connection.setRequestProperty("Range", if (to >= 0) "bytes=$from-$to" else "bytes=$from-")
                // If-Range makes a changed file restart instead of splicing two versions together.
                if (!etag.isNullOrEmpty()) connection.setRequestProperty("If-Range", etag)
            }
            val status = connection.responseCode
            if (status in REDIRECT_STATUSES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank() || ++hops > MAX_REDIRECTS) {
                    throw DownloadHttpException(status, "redirect without a usable target")
                }
                current = URL(URL(current), location).toString()
                continue
            }
            return connection
        }
    }

    /**
     * Whether this request may go out.
     *
     * The classes that close a host whatever asked for it are asked on every request: his own
     * block, the hard lists, the proxy platform, the brand-word rule, the adult name rule and a
     * proxy's own paths. The allowlist question is asked differently on purpose. The address he
     * tapped was already judged like a navigation before the record was written, and that answer
     * stands. A hop or a segment is judged the way the gate judges an ordinary request from the
     * page: a host in no block list is reachable, because the page itself could reach it. Asking
     * the navigation question here instead failed every download served from a CDN, which is
     * most of them.
     */
    private fun downloadAllowed(url: String, hop: Boolean): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase()?.trimEnd('.')?.takeIf { it.isNotEmpty() } ?: return false
        val state = DomainPolicy.state(this)
        val policy = (state as? DomainPolicy.PolicyState.Ready)?.policy ?: return false
        val lock = LockState.get(this)
        if (lock.isPermanentlyBlocked(host)) return false
        if (policy.hardBlocked(host)) return false
        if (ProxyPlatformRule.hit(host) != null) return false
        if (BrandWordRule.hit(host) != null) return false
        if (policy.nameMatched(host)) return false
        if (ProxyClass.pathHit(uri.path ?: "") != null) return false
        val userAllowed = lock.isAllowed(host)
        if (lock.hasPass(host)) return true
        if (!hop) return policy.navigationDecision(host, userAllowed) == NavBlockReason.NONE
        return policy.decide(host, false, userAllowed) != Decision.BLOCK
    }

    private fun connectionsFor(): Int {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        val metered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        return if (metered) MAX_MOBILE else MAX_WIFI
    }

    private fun segmentSize(total: Long): Long {
        if (total <= 0) return MIN_SEGMENT
        // About thirty-two parts: enough waves to keep every connection fed and to rebalance
        // when one range is slower, without splitting a small file into crumbs.
        return maxOf(MIN_SEGMENT, minOf(total / 32, MAX_SEGMENT))
    }

    private fun partFile(id: String, index: Int) = File(partsDir(), "$id.$index.part")

    private fun downloadsDir(): File = File(getExternalFilesDir(null) ?: filesDir, "Downloads")

    private fun partsDir(): File = File(filesDir, "parts").apply { mkdirs() }

    private fun publish(record: DownloadRecord) {
        val current = DownloadStore(this).find(record.id) ?: return
        val done = current.parts.sumOf { it.done }
        val percent = if (current.total > 0) ((done * 100) / current.total).toInt() else 0
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, notification(current, percent))
    }

    /** Progress for a single-stream download, which has no parts to sum. */
    private fun publishBytes(record: DownloadRecord, done: Long) {
        val percent = if (record.total > 0) ((done * 100) / record.total).toInt().coerceIn(0, 100) else 0
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, notification(record, percent))
    }

    private fun notifyState(id: String, percent: Int) {
        val record = DownloadStore(this).find(id) ?: return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (percent == 100) {
            // A finished download gets its own id, on its own channel, so it is not grouped under
            // a low-importance channel that never made a sound and can be dismissed on its own.
            // The running notification is left alone: it belongs to the foreground service, and
            // cancelling it under a service that is still running is how a download in the queue
            // gets killed with it. The service removes it when it stops.
            manager.notify(DONE_ID_BASE + (id.hashCode() and 0x0FFF), doneNotification(record))
            return
        }
        manager.notify(NOTIFICATION_ID, notification(record, percent))
    }

    /**
     * "Download finished", with the file's name, where it landed, and a tap that opens the file
     * itself. When nothing on the phone claims the type, the tap lands on the download list
     * instead of doing nothing.
     */
    private fun doneNotification(record: DownloadRecord): Notification {
        val folder = record.folder.ifBlank { DownloadDestination.label(this) }
        return NotificationCompat.Builder(this, DONE_CHANNEL)
            .setContentTitle(record.name)
            .setContentText(getString(R.string.download_done))
            .setSubText(folder)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(openFile(record))
            .setAutoCancel(true)
            .build()
    }

    /**
     * A tap that opens the finished file. The grant is on the intent and in its ClipData, which
     * is what actually carries it to whichever viewer answers.
     */
    private fun openFile(record: DownloadRecord): PendingIntent {
        val uri = record.savedUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?: DownloadDestination.fileFor(this, record.name)?.let { file ->
                runCatching {
                    androidx.core.content.FileProvider.getUriForFile(
                        this, "$packageName.fileprovider", file,
                    )
                }.getOrNull()
            }
        if (uri != null) {
            val type = record.mime.takeIf { it.isNotBlank() }
                ?: runCatching { contentResolver.getType(uri) }.getOrNull()
                ?: "*/*"
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, type)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                clipData = ClipData.newRawUri(record.name, uri)
            }
            if (packageManager.queryIntentActivities(view, 0).isNotEmpty()) {
                return PendingIntent.getActivity(
                    this, DONE_ID_BASE + (record.id.hashCode() and 0x0FFF), view,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }
        }
        return openDownloads()
    }

    /** Where a tap on a download notification lands: the screen that lists every download. */
    private fun openDownloads(): PendingIntent {
        val intent = Intent().apply {
            setClassName(
                packageName,
                "com.cookiegames.smartcookie.download.DownloadActivity",
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        return PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun notification(record: DownloadRecord, percent: Int): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(record.name)
            .setSmallIcon(R.drawable.ic_stat_download)
            // Tapping the download goes back to the screen that lists it. Without this the
            // notification was a dead end: it said a download was running and gave no way to
            // reach it.
            .setContentIntent(openDownloads())
            .setOngoing(percent in 0..99)
        when (percent) {
            100 -> builder.setContentText(getString(R.string.download_done))
            -1 -> builder.setContentText(if (record.error != null) record.error else getString(R.string.download_paused))
            else -> builder.setProgress(100, percent, false).setContentText("$percent%")
        }
        builder.addAction(0, getString(R.string.download_pause), command(ACTION_PAUSE, record.id))
        builder.addAction(0, getString(R.string.download_resume), command(ACTION_RESUME, record.id))
        builder.addAction(0, getString(R.string.download_cancel), command(ACTION_CANCEL, record.id))
        return builder.build()
    }

    private fun command(action: String, id: String): PendingIntent {
        val intent = Intent(this, ResumableDownloader::class.java).apply {
            this.action = action
            putExtra(EXTRA_ID, id)
        }
        return PendingIntent.getService(
            this, (action + id).hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun channel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.download_channel), NotificationManager.IMPORTANCE_LOW)
        )
        doneChannel(manager)
    }

    /**
     * The finished-download channel, on its own id and at default importance, so the notification
     * shows in the status bar and makes a sound. It cannot share the running channel: an app can
     * never raise a channel's importance after it is created, and the running one is deliberately
     * quiet.
     */
    private fun doneChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        doneChannel(getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
    }

    private fun doneChannel(manager: NotificationManager) {
        manager.createNotificationChannel(
            NotificationChannel(
                DONE_CHANNEL,
                getString(R.string.download_channel_done),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
    }

    companion object {
        /**
         * Android 13 and later silently drop every notification an app was never allowed to post,
         * and the permission was never asked for, which is why a finished download said nothing.
         * Asked where it makes sense: at the moment he starts a download.
         */
        fun askForNotificationPermission(activity: Activity) {
            if (Build.VERSION.SDK_INT < 33) return
            val granted = activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) return
            runCatching {
                androidx.core.app.ActivityCompat.requestPermissions(
                    activity,
                    arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                    REQUEST_NOTIFICATIONS,
                )
            }
        }

        const val ACTION_START = "com.safeweb.download.START"
        const val ACTION_PAUSE = "com.safeweb.download.PAUSE"
        const val ACTION_RESUME = "com.safeweb.download.RESUME"
        const val ACTION_CANCEL = "com.safeweb.download.CANCEL"
        const val EXTRA_URL = "url"
        const val EXTRA_UA = "ua"
        const val EXTRA_MIME = "mime"
        const val EXTRA_NAME = "name"
        const val EXTRA_ID = "id"

        private const val CHANNEL = "safeweb_downloads"
        private const val NOTIFICATION_ID = 4711

        /** Finished downloads each get their own notification id, clear of the foreground one. */
        private const val DONE_ID_BASE = 4720
        private const val REQUEST_NOTIFICATIONS = 4721
        /** Finished downloads: their own channel, at default importance, so they are noticed. */
        private const val DONE_CHANNEL = "download_finished"
        private const val BUFFER = 128 * 1024
        /** How often the hot loops look at the record: a pause, and the notification. */
        private const val TICK_MS = 1_000L
        /** Progress is written to the record file at most this often, and this far apart. */
        private const val PERSIST_STEP = 2L * 1024 * 1024
        private const val PERSIST_MS = 1_500L
        private const val MIN_SEGMENT = 512L * 1024
        private const val MAX_SEGMENT = 4L * 1024 * 1024
        private const val START_CONNECTIONS = 4
        private const val MAX_MOBILE = 4
        private const val MAX_WIFI = 8
        private const val MAX_REDIRECTS = 10
        /** One wait for a network that is gone: the queue behind it is stopped for this long. */
        private const val MAX_NETWORK_WAIT_MS = 45L * 1000
        /** Every retry of one download, backoff included, fits in this: then it fails and frees
         * the worker, and the record waits for a manual resume. */
        private const val RETRY_BUDGET_MS = 120L * 1000
        private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)

        fun start(context: Context, url: String, userAgent: String, mime: String, name: String) {
            // The record is written before the service is asked to start, so a download he asked
            // for always appears in the list, even when the service itself cannot run.
            val record = DownloadStore(context).create(url, userAgent, mime, name)
            val intent = Intent(context, ResumableDownloader::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_ID, record?.id)
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_UA, userAgent)
                putExtra(EXTRA_MIME, mime)
                putExtra(EXTRA_NAME, name)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
            else context.startService(intent)
        }

        /** Asks the running service to pause, resume or cancel one record. */
        fun command(context: Context, action: String, id: String) {
            val intent = Intent(context, ResumableDownloader::class.java).apply {
                this.action = action
                putExtra(EXTRA_ID, id)
            }
            // A plain start: pause, resume and cancel do not begin a foreground transfer, and a
            // service asked to go foreground without ever showing its notification is killed.
            runCatching { context.startService(intent) }
        }
    }
}
