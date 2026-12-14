package com.cookiegames.smartcookie.download

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.cookiegames.smartcookie.R
import com.safeweb.browser.download.DownloadRecord
import com.safeweb.browser.download.DownloadStore
import com.safeweb.browser.policy.ThemeChoice
import java.io.File
import java.util.Locale

/**
 * The downloads screen.
 *
 * He could not see his own downloads: a file went to the phone's Downloads folder and a
 * notification, and the browser itself showed nothing. This lists every record the downloader
 * keeps, with its state and how far it has got, and opens a finished file when it is tapped.
 *
 * It reads the same records the downloader writes, so what it shows is what is on disk rather
 * than a second opinion. While anything is running it redraws once a second and stops when
 * nothing is left to watch, so it costs nothing while the screen sits open and idle.
 */
class DownloadActivity : AppCompatActivity() {

    private lateinit var store: DownloadStore
    private lateinit var root: LinearLayout
    private val handler = Handler(Looper.getMainLooper())

    private val tick = object : Runnable {
        override fun run() {
            render()
            if (store.all().any { it.state == DownloadRecord.State.RUNNING || it.state == DownloadRecord.State.QUEUED }) {
                handler.postDelayed(this, 1000L)
            }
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
        setContentView(ScrollView(this).apply { addView(root) })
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

    private fun render() {
        root.removeAllViews()
        root.addView(label(getString(R.string.safeweb_downloads_title), 22, true, Gravity.START))
        val records = store.all().sortedByDescending { it.state == DownloadRecord.State.RUNNING }
        if (records.isEmpty()) {
            root.addView(label(getString(R.string.safeweb_downloads_empty), 14, false, Gravity.START))
            return
        }
        for (record in records) root.addView(row(record))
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
        card.addView(label(record.name, 15, true, Gravity.START))
        card.addView(label(stateText(record), 13, false, Gravity.START))
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = percent(record)
            if (record.total <= 0L) isIndeterminate = record.state == DownloadRecord.State.RUNNING
        }
        card.addView(bar)
        val file = finishedFile(record)
        if (file != null) {
            card.addView(label(getString(R.string.safeweb_downloads_open), 12, false, Gravity.START))
            card.setOnClickListener { open(file) }
        }
        return card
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
        return "$state  ·  $amount"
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

    private fun downloadsDir(): File = File(getExternalFilesDir(null) ?: filesDir, "Downloads")

    private fun finishedFile(record: DownloadRecord): File? {
        if (record.state != DownloadRecord.State.DONE) return null
        val file = File(downloadsDir(), record.name)
        return if (file.isFile) file else null
    }

    private fun open(file: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, contentResolver.getType(uri) ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.safeweb_downloads_open)))
        }
    }

    private fun label(text: String, sizeSp: Int, bold: Boolean, gravity: Int): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp.toFloat()
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            this.gravity = gravity
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
