package com.safeweb.browser.download

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.cookiegames.smartcookie.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * The Android half of [DownloadSafety]: reads just enough of a finished download to judge it,
 * and asks before anything risky opens.
 *
 * Only the first bytes and, for a zip, the last ones are read. The head carries the magic
 * numbers; the tail carries the zip central directory, whose entry names say whether a zip is
 * really an APK (AndroidManifest.xml) without unpacking it. The reading happens off the main
 * thread and the answer comes back on it, so a large file never freezes the tap that asked.
 *
 * A finished download never opens itself: the notification tap and the list tap both land
 * here, and a risky file needs a second, explicit "open anyway" tap. The dialog also offers
 * deleting the file, because the right answer to a disguised download is usually to be rid
 * of it, not merely to leave it sitting in the folder.
 */
object DownloadSafetyGate {

    private const val HEAD_BYTES = 8192
    private const val TAIL_BYTES = 262144

    /** The settings toggle, on unless he turned it off. HIGH files ask either way. */
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getBoolean(DownloadSafety.PREF_KEY, true)

    /**
     * Judges the file, then either runs [onOpen] straight away or asks first. [onDelete] runs
     * only when he chooses delete in the warning. Both callbacks run on the main thread.
     * Exactly one of open, delete or neither (cancel) happens, and nothing opens on its own.
     */
    fun checkThen(
        activity: Activity,
        fileName: String,
        mime: String?,
        sourceUrl: String?,
        uri: Uri?,
        file: File?,
        onOpen: () -> Unit,
        onDelete: () -> Unit,
    ) {
        Thread {
            val assessment = runCatching { assess(activity, fileName, mime, uri, file) }
                .getOrElse { DownloadSafety.assess(fileName, mime, ByteArray(0)) }
            Handler(Looper.getMainLooper()).post {
                if (activity.isFinishing || activity.isDestroyed) return@post
                if (!assessment.requiresConfirmation(enabled(activity))) {
                    onOpen()
                } else {
                    warn(activity, fileName, sourceUrl, assessment, onOpen, onDelete)
                }
            }
        }.start()
    }

    /** Reads the head (and zip tail) and judges the file. Call off the main thread. */
    fun assess(
        context: Context,
        fileName: String,
        mime: String?,
        uri: Uri?,
        file: File?,
    ): DownloadSafety.Assessment {
        val head = readHead(context, uri, file)
        val entries = if (DownloadSafety.detect(head) == DownloadSafety.Detected.ZIP) {
            val tail = readTail(context, uri, file)
            if (DownloadSafety.containsEntryName(tail, "AndroidManifest.xml")) {
                listOf("AndroidManifest.xml")
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }
        return DownloadSafety.assess(fileName, mime, head, entries)
    }

    private fun warn(
        activity: Activity,
        fileName: String,
        sourceUrl: String?,
        assessment: DownloadSafety.Assessment,
        onOpen: () -> Unit,
        onDelete: () -> Unit,
    ) {
        val lines = ArrayList<String>()
        lines.add(activity.getString(R.string.safeweb_download_safety_intro, fileName))
        for (finding in assessment.findings) {
            lines.add(findingLine(activity, finding, assessment))
        }
        if (assessment.detected != DownloadSafety.Detected.UNKNOWN) {
            lines.add(
                activity.getString(
                    R.string.safeweb_download_safety_detected,
                    detectedName(activity, assessment.detected),
                ),
            )
        }
        // Where it came from is part of the decision for anything that runs: an app from a
        // site he knows is a different question from the same app from a site he does not.
        val host = DownloadSafety.sourceHost(sourceUrl)
        if (host != null) {
            lines.add(activity.getString(R.string.safeweb_download_safety_source, host))
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.safeweb_download_safety_title)
            .setMessage(lines.joinToString("\n\n"))
            .setPositiveButton(R.string.safeweb_download_safety_open_anyway) { _, _ -> onOpen() }
            .setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.safeweb_download_safety_delete) { _, _ -> onDelete() }
            .setCancelable(true)
            .show()
    }

    private fun findingLine(
        activity: Activity,
        finding: DownloadSafety.Finding,
        assessment: DownloadSafety.Assessment,
    ): String = when (finding) {
        DownloadSafety.Finding.RISKY_EXTENSION -> activity.getString(
            R.string.safeweb_download_safety_finding_risky, assessment.extension,
        )
        DownloadSafety.Finding.SCRIPT_EXTENSION -> activity.getString(
            R.string.safeweb_download_safety_finding_script, assessment.extension,
        )
        DownloadSafety.Finding.DOUBLE_EXTENSION -> activity.getString(
            R.string.safeweb_download_safety_finding_double,
            assessment.innerExtension.orEmpty(), assessment.extension,
        )
        DownloadSafety.Finding.EXTENSION_MISMATCH ->
            activity.getString(R.string.safeweb_download_safety_finding_ext_mismatch)
        DownloadSafety.Finding.MIME_MISMATCH ->
            activity.getString(R.string.safeweb_download_safety_finding_mime_mismatch)
        DownloadSafety.Finding.RISKY_MIME ->
            activity.getString(R.string.safeweb_download_safety_finding_risky_mime)
        DownloadSafety.Finding.EXECUTABLE_CONTENT ->
            activity.getString(R.string.safeweb_download_safety_finding_executable)
        DownloadSafety.Finding.APK_CONTENT ->
            activity.getString(R.string.safeweb_download_safety_finding_apk)
        DownloadSafety.Finding.SCRIPT_CONTENT ->
            activity.getString(R.string.safeweb_download_safety_finding_script_content)
        DownloadSafety.Finding.HTML_CONTENT ->
            activity.getString(R.string.safeweb_download_safety_finding_html)
    }

    private fun detectedName(activity: Activity, detected: DownloadSafety.Detected): String =
        activity.getString(
            when (detected) {
                DownloadSafety.Detected.APK -> R.string.safeweb_download_safety_type_apk
                DownloadSafety.Detected.ZIP -> R.string.safeweb_download_safety_type_zip
                DownloadSafety.Detected.PDF -> R.string.safeweb_download_safety_type_pdf
                DownloadSafety.Detected.PE, DownloadSafety.Detected.ELF,
                DownloadSafety.Detected.MACHO, DownloadSafety.Detected.DEX ->
                    R.string.safeweb_download_safety_type_program
                DownloadSafety.Detected.SCRIPT -> R.string.safeweb_download_safety_type_script
                DownloadSafety.Detected.HTML -> R.string.safeweb_download_safety_type_page
                DownloadSafety.Detected.PNG, DownloadSafety.Detected.JPEG,
                DownloadSafety.Detected.GIF -> R.string.safeweb_download_safety_type_image
                DownloadSafety.Detected.OLE -> R.string.safeweb_download_safety_type_document
                DownloadSafety.Detected.UNKNOWN -> R.string.safeweb_download_safety_type_unknown
            },
        )

    private fun readHead(context: Context, uri: Uri?, file: File?): ByteArray {
        val stream: InputStream? = when {
            file != null -> runCatching { file.inputStream() }.getOrNull()
            uri != null -> runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            else -> null
        }
        return stream?.use { readUpTo(it, HEAD_BYTES) } ?: ByteArray(0)
    }

    private fun readTail(context: Context, uri: Uri?, file: File?): ByteArray {
        if (file != null) {
            return runCatching {
                RandomAccessFile(file, "r").use { random ->
                    val start = maxOf(0L, random.length() - TAIL_BYTES)
                    random.seek(start)
                    val buffer = ByteArray((random.length() - start).toInt())
                    random.readFully(buffer)
                    buffer
                }
            }.getOrDefault(ByteArray(0))
        }
        if (uri == null) return ByteArray(0)
        return runCatching {
            val length = context.contentResolver.openAssetFileDescriptor(uri, "r")
                ?.use { it.length } ?: -1L
            val stream = context.contentResolver.openInputStream(uri) ?: return ByteArray(0)
            stream.use {
                if (length > TAIL_BYTES) skipFully(it, length - TAIL_BYTES)
                readUpTo(it, TAIL_BYTES)
            }
        }.getOrDefault(ByteArray(0))
    }

    private fun readUpTo(stream: InputStream, limit: Int): ByteArray {
        val buffer = ByteArray(limit)
        var read = 0
        while (read < limit) {
            val count = stream.read(buffer, read, limit - read)
            if (count < 0) break
            read += count
        }
        return buffer.copyOf(read)
    }

    private fun skipFully(stream: InputStream, bytes: Long) {
        var left = bytes
        val scratch = ByteArray(8192)
        while (left > 0) {
            val skipped = stream.skip(left)
            if (skipped > 0) {
                left -= skipped
            } else {
                val count = stream.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
                if (count < 0) return
                left -= count
            }
        }
    }
}
