package com.cookiegames.smartcookie.download

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.cookiegames.smartcookie.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.safeweb.browser.download.DownloadDestination
import com.safeweb.browser.download.DownloadSafety
import com.safeweb.browser.download.DownloadSafetyGate
import com.safeweb.browser.download.DownloadRecord
import com.safeweb.browser.download.DownloadStore
import com.safeweb.browser.download.ResumableDownloader
import com.safeweb.browser.policy.ThemeChoice
import java.io.File
import java.util.Locale

/**
 * The downloads screen.
 *
 * He could not see his own downloads: a file went to the phone's Downloads folder and a
 * notification, and the browser itself showed nothing. This lists every record the downloader
 * keeps, with its state and how far it has got, and gives each one the actions that fit its
 * state: open, pause, resume, cancel.
 *
 * It reads the same records the downloader writes, so what it shows is what is on disk rather
 * than a second opinion. While anything is running it redraws once a second and stops when
 * nothing is left to watch, so it costs nothing while the screen sits open and idle.
 *
 * Two things it does that the first version did not, both from his report: a finished file opens
 * from wherever it was actually saved (the moved uri, or the app folder through the file
 * provider, with the reason shown when it cannot), and a download that stops moving is marked
 * paused after twenty quiet seconds so a Resume button appears instead of a bar that never fills.
 */
class DownloadActivity : AppCompatActivity() {

    private lateinit var store: DownloadStore
    private lateinit var root: LinearLayout
    private lateinit var scroller: ScrollView
    private val handler = Handler(Looper.getMainLooper())
    private val lastProgress = HashMap<String, Long>()
    private var handledOpenId: String? = null
    private val quietTicks = HashMap<String, Int>()

    private val tick = object : Runnable {
        override fun run() {
            render()
            val watching = store.all().any {
                it.state == DownloadRecord.State.RUNNING || it.state == DownloadRecord.State.QUEUED
            }
            if (watching) handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(ThemeChoice.style(this))
        super.onCreate(savedInstanceState)
        store = DownloadStore(this)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }
        scroller = ScrollView(this).apply { addView(root) }
        setContentView(scroller)
        handleOpenExtra(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenExtra(intent)
    }

    /**
     * A tap on the finished-download notification lands here, not on the file itself, so the
     * safety check in [open] is the one road to opening anything. The id is handled once, so
     * coming back to this screen never reopens a file he already decided about.
     */
    private fun handleOpenExtra(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_OPEN_ID) ?: return
        if (id == handledOpenId) return
        val record = store.find(id) ?: return
        if (record.state != DownloadRecord.State.DONE) return
        handledOpenId = id
        open(record)
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(tick)
    }

    @Deprecated("The folder picker is a plain result, so the screen needs no extra dependency.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_TREE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        DownloadDestination.setTree(this, uri)
        DownloadDestination.setMode(this, DownloadDestination.TREE)
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    private fun render() {
        // The list is rebuilt while anything is running, once a second. Rebuilding it without
        // this put the screen back at the top every second, so a long list could not be read
        // while a download was going. The position is taken before the views go and put back
        // after the new ones are in.
        val keepScroll = if (::scroller.isInitialized) scroller.scrollY else 0
        root.removeAllViews()
        root.addView(header())
        root.addView(destinationRow())
        // Newest first, which is what he asked for: a download he just started is at the top,
        // not under everything he has ever downloaded. Anything still running stays above the
        // finished ones, so a transfer in progress is never pushed off the first screen.
        val records = store.allNewestFirst()
            .sortedByDescending { it.state == DownloadRecord.State.RUNNING }
        if (records.isEmpty()) {
            root.addView(label(getString(R.string.safeweb_downloads_empty), 14, false, Gravity.START))
            return
        }
        for (record in records) root.addView(row(record))
        if (keepScroll > 0 && ::scroller.isInitialized) {
            scroller.post { scroller.scrollTo(0, keepScroll) }
        }
        watchQuiet(records)
    }

    /**
     * A running record whose bytes have not moved for twenty seconds is treated as stopped. The
     * service can be killed by the system without the record ever being told, and a bar that sits
     * still with no way forward is worse than a paused download with a Resume button.
     */
    private fun watchQuiet(records: List<DownloadRecord>) {
        for (record in records) {
            if (record.state != DownloadRecord.State.RUNNING) {
                quietTicks.remove(record.id)
                continue
            }
            val done = record.parts.sumOf { it.done }
            if (lastProgress[record.id] == done) {
                val ticks = (quietTicks[record.id] ?: 0) + 1
                quietTicks[record.id] = ticks
                if (ticks >= 20) {
                    store.pause(record.id)
                    quietTicks.remove(record.id)
                }
            } else {
                lastProgress[record.id] = done
                quietTicks[record.id] = 0
            }
        }
    }

    /**
     * Title on the left, Clear on the right, and Clear only exists when there is something to
     * clear. It is a plain text button, not an icon: the word is the affordance.
     */
    private fun header(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(
            label(getString(R.string.safeweb_downloads_title), 22, true, Gravity.START),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        if (store.all().isNotEmpty()) {
            row.addView(button(getString(R.string.safeweb_downloads_clear)) { askClear() })
        }
        return row
    }

    /**
     * Clearing can mean two very different things, so it asks instead of choosing: the list, or
     * the list and the files. A running or queued download is never touched, because a transfer
     * that disappears mid-flight is how a file goes missing with no explanation.
     */
    private fun askClear() {
        val records = store.all()
        val kept = records.count {
            it.state == DownloadRecord.State.RUNNING || it.state == DownloadRecord.State.QUEUED
        }
        if (records.isEmpty()) {
            toast(getString(R.string.safeweb_downloads_clear_none))
            return
        }
        val options = arrayOf(
            getString(R.string.safeweb_downloads_clear_list_only),
            getString(R.string.safeweb_downloads_clear_files),
        )
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.safeweb_downloads_clear_title)
            .setItems(options) { _, which -> if (which == 0) clear(false) else confirmDelete() }
            .setNegativeButton(android.R.string.cancel, null)
        if (kept > 0) builder.setMessage(getString(R.string.safeweb_downloads_clear_running, kept))
        builder.show()
    }

    private fun confirmDelete() {
        val files = store.all().count {
            it.state != DownloadRecord.State.RUNNING && it.state != DownloadRecord.State.QUEUED
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.safeweb_downloads_clear_confirm_title)
            .setMessage(
                getString(R.string.safeweb_downloads_clear_confirm, files, destinationName()),
            )
            .setPositiveButton(R.string.safeweb_downloads_clear_files) { _, _ -> clear(true) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Clears every record that is not moving. With deleteFiles it also removes the file SafeWeb
     * itself saved, and in both cases the .part files, which is where the storage actually sits.
     */
    private fun clear(deleteFiles: Boolean) {
        val cleared = store.all().filter {
            it.state != DownloadRecord.State.RUNNING && it.state != DownloadRecord.State.QUEUED
        }
        if (cleared.isEmpty()) {
            toast(getString(R.string.safeweb_downloads_clear_running, 1))
            return
        }
        var deleted = 0
        var alreadyGone = 0
        for (record in cleared) {
            partsFor(record.id).forEach { it.delete() }
            if (!deleteFiles) continue
            val gone = runCatching {
                val uri = record.savedUri
                when {
                    !uri.isNullOrBlank() ->
                        contentResolver.delete(android.net.Uri.parse(uri), null, null) > 0
                    else -> File(DownloadDestination.stagingDir(this), record.name).delete()
                }
            }.getOrDefault(false)
            if (gone) deleted++ else alreadyGone++
        }
        store.remove(cleared.map { it.id })
        toast(
            if (alreadyGone > 0) {
                getString(R.string.safeweb_downloads_clear_partial, cleared.size, deleted, alreadyGone)
            } else {
                getString(R.string.safeweb_downloads_clear_done, cleared.size)
            },
        )
        refreshSoon()
    }

    /** The scratch files a download leaves in the app folder while it runs. */
    private fun partsFor(id: String): List<File> {
        val dir = File(filesDir, "parts")
        return dir.listFiles()?.filter { it.name.startsWith("$id.") } ?: emptyList()
    }

    private fun destinationRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val text = TextView(this).apply {
            this.text = getString(R.string.safeweb_downloads_save_to, destinationName())
            textSize = 13f
            setPadding(0, dp(8), dp(8), dp(8))
        }
        row.addView(text, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(button(getString(R.string.safeweb_downloads_change)) { chooseDestination() })
        return row
    }

    private fun destinationName(): String = when (DownloadDestination.mode(this)) {
        DownloadDestination.PUBLIC -> getString(R.string.safeweb_downloads_dest_public)
        DownloadDestination.TREE -> DownloadDestination.tree(this)?.lastPathSegment
            ?: getString(R.string.safeweb_downloads_dest_tree)
        else -> getString(R.string.safeweb_downloads_dest_app)
    }

    private fun chooseDestination() {
        val options = arrayOf(
            getString(R.string.safeweb_downloads_dest_app),
            getString(R.string.safeweb_downloads_dest_public),
            getString(R.string.safeweb_downloads_choose_folder),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.safeweb_downloads_pick_folder_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        DownloadDestination.setMode(this, DownloadDestination.APP)
                        handler.removeCallbacks(tick); handler.post(tick)
                    }
                    1 -> {
                        DownloadDestination.setMode(this, DownloadDestination.PUBLIC)
                        handler.removeCallbacks(tick); handler.post(tick)
                    }
                    else -> pickFolder()
                }
            }
            .show()
    }

    private fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        }
        runCatching { startActivityForResult(intent, REQUEST_TREE) }
            .onFailure { toast(getString(R.string.safeweb_downloads_no_folder_picker)) }
    }

    private fun row(record: DownloadRecord): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundResource(R.drawable.toolbar_dark)
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            params.topMargin = dp(10)
            layoutParams = params
        }
        // A record made before the fix still carries the server's percent codes, so the name is
        // decoded for display while the file is looked for under the name it was actually saved as.
        // The whole row is the target, not a small link: he reads the name first and taps it.
        card.minimumHeight = dp(56)
        card.isClickable = true
        card.isFocusable = true
        card.addView(label(com.safeweb.browser.download.DownloadNames.decode(record.name), 17, true, Gravity.START))
        card.addView(label(stateText(record), 13, false, Gravity.START))
        // Where the file went. The line is its own tap target so it can open the folder while
        // the row itself still opens the file.
        val folder = record.folder.ifBlank { DownloadDestination.label(this) }
        val folderLine = label(getString(R.string.safeweb_downloads_save_to, folder), 12, false, Gravity.START).apply {
            setTextColor(0xFF8AB4F8.toInt())
            if (record.state == DownloadRecord.State.DONE) setOnClickListener { openFolder() }
        }
        card.addView(folderLine)
        // Where it came from, and a warning in the list itself for a risky type, so the
        // decision starts before the tap. This is the name-and-claimed-type half of the
        // check; the bytes are read when he actually taps to open.
        DownloadSafety.sourceHost(record.url)?.let { host ->
            card.addView(label(getString(R.string.safeweb_downloads_source_row, host), 12, false, Gravity.START))
        }
        val quickCheck = DownloadSafety.assess(record.name, record.mime, ByteArray(0))
        if (quickCheck.tier != DownloadSafety.Tier.NONE) {
            card.addView(
                label(
                    getString(R.string.safeweb_downloads_risky_row, quickCheck.extension),
                    12, true, Gravity.START,
                ).apply { setTextColor(0xFFFFB74D.toInt()) },
            )
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = percent(record)
            if (record.total <= 0L) isIndeterminate = record.state == DownloadRecord.State.RUNNING
        }
        card.addView(bar)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        if (record.state == DownloadRecord.State.DONE) {
            actions.addView(button(getString(R.string.safeweb_downloads_open)) { open(record) })
            if (DownloadDestination.mode(this) == DownloadDestination.APP) {
                actions.addView(button(getString(R.string.safeweb_downloads_move)) { moveToPublic(record) })
            }
            // Tapping anywhere on the row opens the file, so the button is an affordance and
            // never the only thing that can be hit.
            card.setOnClickListener { open(record) }
        } else {
            card.setOnClickListener(null)
            card.isClickable = false
        }
        when (record.state) {
            DownloadRecord.State.RUNNING, DownloadRecord.State.QUEUED -> {
                actions.addView(button(getString(R.string.download_pause)) {
                    ResumableDownloader.command(this, ResumableDownloader.ACTION_PAUSE, record.id)
                    refreshSoon()
                })
                actions.addView(button(getString(R.string.download_cancel)) {
                    ResumableDownloader.command(this, ResumableDownloader.ACTION_CANCEL, record.id)
                    refreshSoon()
                })
            }
            DownloadRecord.State.PAUSED, DownloadRecord.State.FAILED -> {
                actions.addView(button(getString(R.string.download_resume)) {
                    ResumableDownloader.command(this, ResumableDownloader.ACTION_RESUME, record.id)
                    refreshSoon()
                })
                actions.addView(button(getString(R.string.download_cancel)) {
                    ResumableDownloader.command(this, ResumableDownloader.ACTION_CANCEL, record.id)
                    refreshSoon()
                })
            }
            else -> Unit
        }
        if (actions.childCount > 0) card.addView(actions)
        return card
    }

    /** Opens the folder the finished files go to, in whatever file manager he has. */
    private fun openFolder() {
        val target = when (DownloadDestination.mode(this)) {
            DownloadDestination.PUBLIC -> Uri.parse(
                "content://com.android.externalstorage.documents/document/primary%3ADownload%2FSafeWeb",
            )
            DownloadDestination.TREE -> DownloadDestination.tree(this)
            else -> null
        }
        if (target == null) {
            toast(getString(R.string.safeweb_downloads_folder_app))
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(target, "vnd.android.document/directory")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(intent, getString(R.string.safeweb_downloads_open_folder)))
        }.onFailure { toast(getString(R.string.safeweb_downloads_folder_app)) }
    }

    /** Takes a finished file out of the app folder and puts it where he can see it. */
    private fun moveToPublic(record: DownloadRecord) {
        val file = File(DownloadDestination.stagingDir(this), record.name)
        if (!file.exists()) {
            toast(getString(R.string.safeweb_downloads_folder_app))
            return
        }
        val uri = DownloadDestination.moveToPublic(this, file, record.name, record.mime)
        if (uri == null) {
            toast(getString(R.string.safeweb_downloads_folder_app))
            return
        }
        store.update(record.copy(savedUri = uri.toString(), folder = "Download/SafeWeb"))
        toast(getString(R.string.safeweb_downloads_save_to, "Download/SafeWeb"))
        refreshSoon()
    }

    private fun refreshSoon() {
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 400L)
    }

    private fun stateText(record: DownloadRecord): String {
        val done = record.parts.sumOf { it.done }
        val size = if (record.total > 0L) record.total else done
        val state = when (record.state) {
            DownloadRecord.State.RUNNING -> getString(R.string.safeweb_downloads_running)
            DownloadRecord.State.QUEUED -> getString(R.string.safeweb_downloads_queued)
            DownloadRecord.State.PAUSED -> getString(R.string.safeweb_downloads_paused)
            DownloadRecord.State.DONE -> getString(R.string.safeweb_downloads_done)
            DownloadRecord.State.FAILED -> getString(R.string.safeweb_downloads_failed)
            DownloadRecord.State.CANCELED -> getString(R.string.safeweb_downloads_canceled)
        }
        val amount = String.format(Locale.US, "%s / %s", bytes(done), bytes(size))
        val connections = if (record.state == DownloadRecord.State.RUNNING && record.connections > 1) {
            "  ·  " + getString(R.string.safeweb_downloads_connections, record.connections)
        } else ""
        val failure = record.error?.takeIf { record.state == DownloadRecord.State.FAILED }?.let { "  ·  $it" } ?: ""
        return "$state  ·  $amount$connections$failure"
    }

    private fun percent(record: DownloadRecord): Int {
        if (record.total <= 0L) return 0
        val done = record.parts.sumOf { it.done }
        return ((done * 1000) / record.total).toInt().coerceIn(0, 1000)
    }

    private fun bytes(value: Long): String = when {
        value <= 0L -> "0 KB"
        value < 1024 -> "$value B"
        value < 1024 * 1024 -> String.format(Locale.US, "%.0f KB", value / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", value / (1024.0 * 1024.0))
    }

    /**
     * Opens the file the record actually produced: the uri it was moved to when it left the app
     * folder, otherwise the local file through the provider. Every failure is said out loud - a
     * tap that does nothing is the bug he reported.
     */
    private fun open(record: DownloadRecord) {
        val moved = record.savedUri?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (moved != null) {
            checkThenOpen(record, moved, null)
            return
        }
        val file = File(DownloadDestination.stagingDir(this), record.name)
        if (!file.isFile) {
            toast(getString(R.string.safeweb_downloads_missing, record.name))
            return
        }
        val uri = runCatching {
            FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        }.getOrNull()
        if (uri == null) {
            toast(getString(R.string.safeweb_downloads_cant_open))
            return
        }
        checkThenOpen(record, uri, file)
    }

    /**
     * Nothing opens straight from a tap any more: the file is checked against its name, its
     * claimed type and its own first bytes first, and a risky or disguised one asks, with
     * open, cancel and delete as the choices. A finished download never opens itself either;
     * the notification tap arrives here like any other.
     */
    private fun checkThenOpen(record: DownloadRecord, uri: Uri, file: File?) {
        DownloadSafetyGate.checkThen(
            activity = this,
            fileName = record.name,
            mime = record.mime,
            sourceUrl = record.url,
            uri = if (file == null) uri else null,
            file = file,
            onOpen = { launch(uri, record.mime) },
            onDelete = { deleteDownload(record, uri, file) },
        )
    }

    /** Deletes the file and its record, the way out the safety warning offers. */
    private fun deleteDownload(record: DownloadRecord, uri: Uri, file: File?) {
        runCatching {
            if (file != null) file.delete() else contentResolver.delete(uri, null, null)
        }
        partsFor(record.id).forEach { it.delete() }
        store.remove(listOf(record.id))
        toast(getString(R.string.safeweb_download_safety_deleted, record.name))
        refreshSoon()
    }

    /**
     * Hands the file to whichever app opens its type.
     *
     * Three things had to be true for the tap to work, and none of them were: the intent has to
     * carry the uri in its ClipData, which is what a viewer actually receives, the chooser has to
     * carry the read grant itself, and the grant has to be given to each viewer by name, because
     * a chooser does not pass it on. Without a viewer the tap now says so instead of doing
     * nothing.
     */
    private fun launch(uri: Uri, mime: String) {
        val type = mime.takeIf { it.isNotBlank() }
            ?: runCatching { contentResolver.getType(uri) }.getOrNull()
            ?: "*/*"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("download", uri)
        }
        val viewers = runCatching { packageManager.queryIntentActivities(intent, 0) }.getOrDefault(emptyList())
        if (viewers.isEmpty()) {
            toast(getString(R.string.safeweb_downloads_cant_open))
            return
        }
        for (viewer in viewers) {
            runCatching {
                grantUriPermission(
                    viewer.activityInfo.packageName,
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
        // Straight to ACTION_VIEW, not through a chooser: the phone then opens it with the app
        // he set as the default for that type, and only asks when there is no default.
        runCatching { startActivity(intent) }
            .onFailure { toast(getString(R.string.safeweb_downloads_cant_open)) }
    }

    private fun button(text: String, onClick: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 14f
            minHeight = dp(48)
            minimumHeight = dp(48)
            minWidth = dp(96)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            setOnClickListener { onClick() }
        }

    private fun label(text: String, sizeSp: Int, bold: Boolean, gravity: Int): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp.toFloat()
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            this.gravity = gravity
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_TREE = 4712

        /** The finished download a notification tap wants opened, through the safety check. */
        const val EXTRA_OPEN_ID = "open_download_id"
    }
}
