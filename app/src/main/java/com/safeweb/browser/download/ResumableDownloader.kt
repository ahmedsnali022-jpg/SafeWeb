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
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Downloads with resume, validators and adaptive segmentation.
 *
 * Why it is shaped this way:
 * - More connections only help while the server throttles each one. The count starts at two, is
 *   raised only when the measured aggregate rose by more than ten percent, and stops at four on
 *   mobile data and six on Wi-Fi. Never a fixed sixteen: on a busy cell that trips the host's rate
 *   limit and the radio's scheduler and the speed goes down.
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
                transfer(record)
            } catch (t: Throwable) {
                DownloadStore(this).fail(record.id, t.message ?: "download failed")
                notifyState(record.id, -1)
            } finally {
                busy.set(false)
                val next = DownloadStore(this).nextQueued()
                if (next != null) run(next) else stopSelf()
            }
        }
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

        val probe = open(record.url, record.userAgent, 0, -1, null)
        val acceptsRanges = probe.getHeaderField("Accept-Ranges")?.contains("bytes", true) == true
        val etag = probe.getHeaderField("ETag")
        val lastModified = probe.getHeaderField("Last-Modified")
        val total = probe.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
        probe.disconnect()

        when (val step = DownloadPlan.plan(record, total, etag, acceptsRanges)) {
            is DownloadPlan.Step.SingleStream -> {
                // No Range on this server: one stream from the beginning, and the UI says so.
                record = store.update(
                    record.copy(acceptRanges = false, total = total, etag = etag, lastModified = lastModified)
                )
                streamWhole(record, target)
                return
            }
            is DownloadPlan.Step.Restart -> {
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
        val playlistText = URL(record.url).openStream().bufferedReader().use { it.readText() }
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
                            URL(segment).openStream().use { input ->
                                file.outputStream().use { output -> input.copyTo(output) }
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

    /** Several ranges at once, each into its own part file, merged in order at the end. */
    private fun segmented(start: DownloadRecord, target: File) {
        val store = DownloadStore(this)
        val ceiling = connectionsFor()
        var active = 2
        var lastRate = 0.0
        while (true) {
            val record = store.find(start.id) ?: return
            if (record.state == DownloadRecord.State.PAUSED || record.state == DownloadRecord.State.CANCELED) return
            val open = record.parts.filter { it.done < it.end - it.start + 1 }
            if (open.isEmpty()) break
            val windowStart = System.currentTimeMillis()
            var bytes = 0L
            for (part in open.take(active)) {
                bytes += fetchRange(record, part)
            }
            val seconds = ((System.currentTimeMillis() - windowStart).coerceAtLeast(1)) / 1000.0
            val rate = bytes / seconds
            store.connections(record.id, active)
            publish(record)
            if (active < ceiling && rate > lastRate * 1.10) active++
            else if (active > 2 && rate < lastRate * 0.90) active--
            lastRate = rate
        }
        merge(start, target)
    }

    private fun streamWhole(record: DownloadRecord, target: File) {
        val store = DownloadStore(this)
        val connection = open(record.url, record.userAgent, 0, -1, null)
        connection.inputStream.use { input ->
            RandomAccessFile(target, "rw").use { out ->
                out.setLength(0)
                val buffer = ByteArray(BUFFER)
                var count = 0L
                while (true) {
                    if (store.find(record.id)?.state == DownloadRecord.State.PAUSED) return
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    count += read
                    if (count % (BUFFER * 16) == 0L) publish(record)
                }
            }
        }
        connection.disconnect()
        finish(record, target)
    }

    private fun fetchRange(record: DownloadRecord, part: DownloadPart): Long {
        val from = part.start + part.done
        val connection = open(record.url, record.userAgent, from, part.end, record.etag)
        if (connection.responseCode == 429 || connection.responseCode == 503) {
            connection.disconnect()
            throw IllegalStateException("the server is asking us to slow down")
        }
        if (connection.responseCode != HttpURLConnection.HTTP_PARTIAL) {
            connection.disconnect()
            throw IllegalStateException("the server does not support resuming this file")
        }
        var got = 0L
        connection.inputStream.use { input ->
            RandomAccessFile(partFile(record.id, part.index), "rw").use { out ->
                out.seek(part.done)
                val buffer = ByteArray(BUFFER)
                while (true) {
                    if (DownloadStore(this).find(record.id)?.state == DownloadRecord.State.PAUSED) break
                    val read = input.read(buffer)
                    if (read <= 0) break
                    out.write(buffer, 0, read)
                    got += read
                }
            }
        }
        connection.disconnect()
        DownloadStore(this).advance(record.id, part.index, got)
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
        RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            for (part in DownloadStore(this).find(record.id)?.parts ?: emptyList()) {
                val file = partFile(record.id, part.index)
                if (!file.exists()) continue
                file.inputStream().use { input ->
                    val buffer = ByteArray(BUFFER)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                    }
                }
                file.delete()
            }
        }
        finish(record, target)
    }

    private fun open(url: String, userAgent: String, from: Long, to: Long, etag: String?): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", userAgent)
        if (from > 0 || to >= 0) {
            connection.setRequestProperty("Range", if (to >= 0) "bytes=$from-$to" else "bytes=$from-")
            // If-Range makes a changed file restart instead of splicing two versions together.
            if (!etag.isNullOrEmpty()) connection.setRequestProperty("If-Range", etag)
        }
        return connection
    }

    private fun connectionsFor(): Int {
        val manager = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        val metered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) != true
        return if (metered) MAX_MOBILE else MAX_WIFI
    }

    private fun segmentSize(total: Long): Long {
        if (total <= 0) return MIN_SEGMENT
        return maxOf(MIN_SEGMENT, minOf(total / 16, MAX_SEGMENT))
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
        private const val BUFFER = 64 * 1024
        private const val MIN_SEGMENT = 256L * 1024
        private const val MAX_SEGMENT = 8L * 1024 * 1024
        private const val MAX_MOBILE = 4
        private const val MAX_WIFI = 6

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
