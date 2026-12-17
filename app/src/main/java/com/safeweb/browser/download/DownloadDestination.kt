package com.safeweb.browser.download

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/**
 * Where a finished download is put.
 *
 * Three choices, in the order they cost him something:
 * - APP, the app's own folder. No permission, always writable, and it is where the file lives
 *   while it downloads. This is the default.
 * - PUBLIC, the phone's Downloads folder, so the file shows up in any file manager. Written
 *   through MediaStore, which needs no storage permission on Android 10 and later.
 * - TREE, a folder he picked himself. Written through the document provider he chose, and the
 *   permission to it is kept, so the choice survives a reboot.
 *
 * A move is a copy then a delete, and the local copy is only deleted once the copy succeeded. A
 * failure here never loses the file: it stays where it was downloaded and the caller keeps using
 * that path.
 */
object DownloadDestination {

    const val APP = "app"
    const val PUBLIC = "public"
    const val TREE = "tree"

    private const val PREFS = "safeweb_downloads"
    private const val KEY_MODE = "destination_mode"
    private const val KEY_TREE = "destination_tree"

    // The public folder is the default because a file he cannot find is a file he does not
    // have: on Android 11 and later the app folder is invisible to every file manager.
    fun mode(context: Context): String =
        prefs(context).getString(KEY_MODE, PUBLIC)?.takeIf { it in setOf(APP, PUBLIC, TREE) } ?: PUBLIC

    fun tree(context: Context): Uri? =
        prefs(context).getString(KEY_TREE, null)?.takeIf { it.isNotBlank() }?.let(Uri::parse)

    fun setMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_MODE, mode).apply()
    }

    fun setTree(context: Context, uri: Uri) {
        prefs(context).edit().putString(KEY_TREE, uri.toString()).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The folder a finished file lands in, in words a person can read. */
    fun label(context: Context): String = when (mode(context)) {
        PUBLIC -> "Download/SafeWeb"
        TREE -> tree(context)?.lastPathSegment?.substringAfter(':') ?: "Download/SafeWeb"
        else -> stagingDir(context).absolutePath
    }

    /** Moves a finished file out of the app folder and into the public Downloads folder. */
    fun moveToPublic(context: Context, file: File, name: String, mime: String): Uri? =
        runCatching { toPublic(context, file, name, mime) }.getOrNull()

    /** The finished file itself, when it is still in the app folder, or null. */
    fun fileFor(context: Context, name: String): File? =
        File(stagingDir(context), name).takeIf { it.isFile }

    /** The folder the downloader writes into before anything is moved. */
    fun stagingDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "Downloads").apply { mkdirs() }

    /**
     * Puts a finished file where he asked for it. Returns the uri to open it with, or null when
     * it stays in the app folder, in which case the caller opens the file itself.
     */
    fun publish(context: Context, file: File, name: String, mime: String): Uri? = runCatching {
        val type = mime.ifBlank { "application/octet-stream" }
        when (mode(context)) {
            PUBLIC -> toPublic(context, file, name, type)
            TREE -> toTree(context, file, name, type)
            else -> null
        }
    }.getOrNull()

    private fun toPublic(context: Context, file: File, name: String, mime: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Before Android 10 the public folder needs a write permission this app does not
            // ask for, so the file stays in the app folder rather than failing silently.
            return null
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/SafeWeb")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        val copied = runCatching {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        }.getOrDefault(false)
        if (!copied) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        runCatching { resolver.update(uri, done, null, null) }
        file.delete()
        return uri
    }

    private fun toTree(context: Context, file: File, name: String, mime: String): Uri? {
        val tree = tree(context) ?: return null
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree),
        )
        val created = runCatching { DocumentsContract.createDocument(resolver, parent, mime, name) }
            .getOrNull() ?: return null
        val copied = runCatching {
            resolver.openOutputStream(created)?.use { out -> file.inputStream().use { it.copyTo(out) } } != null
        }.getOrDefault(false)
        if (!copied) {
            runCatching { DocumentsContract.deleteDocument(resolver, created) }
            return null
        }
        file.delete()
        return created
    }
}
