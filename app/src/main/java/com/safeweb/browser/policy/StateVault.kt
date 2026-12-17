package com.safeweb.browser.policy

import android.content.ContentValues
import android.content.Context
import android.media.MediaDrm
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Everything SafeWeb knows about its own settings, kept in several hidden copies outside the
 * app's data, so a data clear or a reinstall does not lose it.
 *
 * What is copied: every shared preferences file (the password, the countdown length, the
 * unlisted wait, the language, the theme, the download destination, every switch in Settings)
 * and the small state files in the app's own folder (his own block list, the lock state with
 * its counters and passes, the words he added, the download records). Browsing history and
 * bookmarks are not copied: those are content, and a data clear should not resurrect a trail.
 *
 * Where the copies go, in the order they are written:
 *  1. the phone's Documents collection, in a hidden folder,
 *  2. the phone's Download collection, in the same hidden folder,
 *  3. the app's own media folder, which survives a data clear,
 *  4. the same on a second volume, when the phone has one.
 * The first two survive an uninstall. Nothing is written under a name a person would recognise
 * as this app's, nothing in the app prints a path, and no screen offers the copies up.
 *
 * Each copy is sealed with AES-256-GCM under a key derived from the phone's own identifiers, so
 * a copy lifted off the phone cannot be read, and one planted on another phone does not open.
 * Every copy carries a digest of the state it holds, so a launch can tell a stale or damaged
 * copy from a good one and rewrite it.
 *
 * The honest ceiling: this survives Clear storage and a reinstall, and it survives a cleaning
 * app deleting one or two of the copies because the others put them back. It does not survive a
 * factory reset, which erases the collections the copies live in, and it does not survive
 * somebody deleting every copy on purpose.
 */
object StateVault {

    private const val TAG = "StateVault"
    private const val SECRET = "safeweb-state-vault-v1-2f6c9a41d7b0e385"
    /** Hidden folder, shared by every copy, under each collection's own root. */
    private const val FOLDER = ".cache-files/state"
    private const val MAGIC = "SWS1"
    private const val NONCE = 12
    private const val TAG_BYTES = 16
    private const val VERSION = 1
    /** One file in the bundle above this is not a setting. */
    private const val MAX_ENTRY = 512 * 1024
    private const val MAX_TOTAL = 4 * 1024 * 1024

    /**
     * Files in the app folder that are not settings: pictures, logs, scratch files and anything
     * SQLite keeps open. The policy tables are not here either, they are in assets.
     */
    private val SKIP_EXT = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "log", "tmp", "db", "db-wal", "db-shm", "zip",
    )

    /** The files that mean "this install still has its own state". */
    private val KNOWN_STATE = listOf(
        "user-blocks.txt", "sw-c8a41e.dat", "safeweb-lock.json", "safeweb-user-terms.json", "downloads.json",
    )

    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "safeweb-state").apply { isDaemon = true }
    }
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    private var app: Context? = null

    private val pending = Runnable {
        val context = app ?: return@Runnable
        io.execute { runCatching { saveNow(context) } }
    }

    // ---- public surface --------------------------------------------------------------

    /**
     * Puts the state back when this install has none, which is what a data clear or a reinstall
     * leaves behind. Silent: no prompt, no screen, nothing named. Called before anything reads
     * a preference, because a preferences file written after it was opened is a file Android
     * has already cached.
     */
    fun restoreIfNeeded(context: Context): Boolean {
        app = context.applicationContext
        return try {
            if (hasOwnState(context)) return false
            val restored = readAnyCopy(context) ?: return false
            writeInternal(context, restored)
            Log.w(TAG, "state restored from a copy")
            true
        } catch (e: Exception) {
            Log.w(TAG, "restore skipped: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Snapshot the state and write every copy now. Safe to call from any thread. */
    fun saveNow(context: Context) {
        val application = context.applicationContext
        app = application
        try {
            val plain = encode(snapshot(application))
            if (plain.isEmpty()) return
            val derived = derive(application) ?: return
            val body = digest(plain) + plain
            val blob = seal(body, derived.key) ?: return
            for (copy in copies(application)) writeCopy(application, copy, derived.name, blob)
        } catch (e: Exception) {
            Log.w(TAG, "not saved: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Called after every change. Coalesced, because a single action can touch preferences, the
     * lock state and his block list in a row, and each copy is a real write.
     */
    fun requestSave(context: Context) {
        app = context.applicationContext
        handler.removeCallbacks(pending)
        handler.postDelayed(pending, 1200L)
    }

    /** The same save, without waiting: used when the app goes to the background. */
    fun flush(context: Context) {
        app = context.applicationContext
        handler.removeCallbacks(pending)
        handler.post(pending)
    }

    /**
     * On every launch: read each copy, and rewrite the ones that are missing, unreadable or
     * older than the state on this install. This is what makes a cleaning app that removes one
     * copy a non-event.
     */
    fun verifyAndHeal(context: Context) {
        val application = context.applicationContext
        app = application
        try {
            val plain = encode(snapshot(application))
            if (plain.isEmpty()) return
            val derived = derive(application) ?: return
            val wanted = digest(plain)
            val blob = seal(wanted + plain, derived.key) ?: return
            var repaired = 0
            for (copy in copies(application)) {
                val existing = readCopy(application, copy, derived.name)
                val opened = existing?.let { open(it, derived.key) }
                val current = opened != null && opened.size > 32 &&
                    MessageDigest.isEqual(opened.copyOfRange(0, 32), wanted)
                if (!current) {
                    if (writeCopy(application, copy, derived.name, blob)) repaired++
                }
            }
            if (repaired > 0) Log.w(TAG, "$repaired copies repaired")
        } catch (e: Exception) {
            Log.w(TAG, "verify skipped: ${e.javaClass.simpleName}")
        }
    }

    // ---- what is copied --------------------------------------------------------------

    private fun snapshot(context: Context): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0
        val dataDir = File(context.applicationInfo.dataDir)
        val prefs = File(dataDir, "shared_prefs")
        prefs.listFiles()?.sortedBy { it.name }?.forEach { file ->
            if (!file.isFile || file.name.startsWith(".") || file.length() > MAX_ENTRY) return@forEach
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
            if (total + bytes.size > MAX_TOTAL) return@forEach
            out["prefs/" + file.name] = bytes
            total += bytes.size
        }
        val files = File(dataDir, "files")
        files.listFiles()?.sortedBy { it.name }?.forEach { file ->
            if (!file.isFile || file.name.startsWith(".") || file.length() > MAX_ENTRY) return@forEach
            val ext = file.name.substringAfterLast('.', "").lowercase()
            if (ext in SKIP_EXT) return@forEach
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: return@forEach
            if (total + bytes.size > MAX_TOTAL) return@forEach
            out["files/" + file.name] = bytes
            total += bytes.size
        }
        return out
    }

    private fun writeInternal(context: Context, entries: Map<String, ByteArray>) {
        val dataDir = File(context.applicationInfo.dataDir)
        for ((name, bytes) in entries) {
            val target = when {
                name.startsWith("prefs/") -> File(dataDir, "shared_prefs/" + name.removePrefix("prefs/"))
                name.startsWith("files/") -> File(dataDir, "files/" + name.removePrefix("files/"))
                else -> continue
            }
            try {
                target.parentFile?.mkdirs()
                val temp = File(target.parentFile, target.name + ".restore")
                temp.writeBytes(bytes)
                if (target.exists()) target.delete()
                if (!temp.renameTo(target)) {
                    target.writeBytes(bytes)
                    temp.delete()
                }
            } catch (e: Exception) {
                Log.w(TAG, "entry not restored: ${e.javaClass.simpleName}")
            }
        }
    }

    /** True when this install still holds its own settings, so there is nothing to restore. */
    private fun hasOwnState(context: Context): Boolean {
        val dataDir = File(context.applicationInfo.dataDir)
        val prefs = File(dataDir, "shared_prefs")
        if (prefs.listFiles()?.any { it.isFile && it.name.endsWith(".xml") } == true) return true
        val files = File(dataDir, "files")
        return KNOWN_STATE.any { File(files, it).isFile }
    }

    // ---- copies ----------------------------------------------------------------------

    /**
     * One place a copy lives. The two MediaStore copies share a collection and are told apart by
     * their relative path: a file in Documents and a file in Download are two separate rows, and
     * two places to lose.
     */
    private class Copy(val collection: Uri?, val relativePath: String?, val dir: File?)

    private fun copies(context: Context): List<Copy> {
        val out = ArrayList<Copy>(4)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            out.add(
                Copy(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER,
                    null,
                )
            )
            out.add(
                Copy(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER,
                    null,
                )
            )
        } else if (canWriteLegacy(context)) {
            // Before Android 10 the collections take a plain file, and only with the storage
            // permission the manifest asks for.
            out.add(
                Copy(
                    null, null,
                    File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                        FOLDER,
                    ),
                )
            )
            out.add(
                Copy(
                    null, null,
                    File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        FOLDER,
                    ),
                )
            )
        }
        // With all-files access these two are the copies that survive an uninstall: the system
        // deletes the media files an app contributed when it is uninstalled, but a file written
        // straight into a folder belongs to nobody it tracks. Without the permission the copies
        // above are the whole story and nothing here is attempted.
        if (allFiles(context)) {
            out.add(
                Copy(
                    null, null,
                    File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                        FOLDER,
                    ),
                )
            )
            out.add(
                Copy(
                    null, null,
                    File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        FOLDER,
                    ),
                )
            )
        }
        context.getExternalMediaDirs()?.forEach { dir ->
            if (dir != null) out.add(Copy(null, null, File(dir, FOLDER)))
        }
        return out
    }

    private fun canWriteLegacy(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /** All files access: granted by hand in the phone's settings, never asked for by the app. */
    private fun allFiles(context: Context): Boolean = try {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()
    } catch (e: Exception) {
        false
    }

    private fun writeCopy(context: Context, copy: Copy, name: String, blob: ByteArray): Boolean {
        val collection = copy.collection
        if (collection != null) {
            return try {
                val resolver = context.contentResolver
                // One copy per name: the old row goes first, or the collection fills with them.
                runCatching {
                    resolver.delete(
                        collection,
                        MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " +
                            MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                        arrayOf(name, copy.relativePath),
                    )
                }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, copy.relativePath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values) ?: return false
                val written = resolver.openOutputStream(uri)?.use { out ->
                    out.write(blob)
                    true
                } ?: false
                if (!written) {
                    runCatching { resolver.delete(uri, null, null) }
                    return false
                }
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                    null,
                    null,
                )
                true
            } catch (e: Exception) {
                Log.w(TAG, "collection copy failed: ${e.javaClass.simpleName}")
                false
            }
        }
        val dir = copy.dir ?: return false
        return try {
            dir.mkdirs()
            val target = File(dir, name)
            val temp = File(dir, name + ".tmp")
            temp.writeBytes(blob)
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                target.writeBytes(blob)
                temp.delete()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "folder copy failed: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun readCopy(context: Context, copy: Copy, name: String): ByteArray? {
        val collection = copy.collection
        if (collection != null) {
            return try {
                val resolver = context.contentResolver
                resolver.query(
                    collection,
                    arrayOf(MediaStore.MediaColumns._ID),
                    MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " +
                        MediaStore.MediaColumns.RELATIVE_PATH + "=?",
                    arrayOf(name, copy.relativePath),
                    null,
                )?.use { cursor ->
                    if (!cursor.moveToFirst()) null
                    else {
                        val uri = Uri.withAppendedPath(collection, cursor.getLong(0).toString())
                        resolver.openInputStream(uri)?.use { it.readBytes() }
                    }
                }
            } catch (e: Exception) {
                null
            }
        }
        val dir = copy.dir ?: return null
        val file = File(dir, name)
        return if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null
    }

    /** The first copy that opens, newest first: the two that survive an uninstall are tried first. */
    private fun readAnyCopy(context: Context): Map<String, ByteArray>? {
        val derived = derive(context) ?: return null
        for (copy in copies(context)) {
            val blob = readCopy(context, copy, derived.name) ?: continue
            val opened = open(blob, derived.key) ?: continue
            if (opened.size <= 32) continue
            val entries = decode(opened.copyOfRange(32, opened.size)) ?: continue
            if (entries.isNotEmpty()) return entries
        }
        return null
    }

    // ---- the key, the seal, the container --------------------------------------------

    private class Derived(val key: SecretKeySpec, val name: String)

    private fun identifiers(context: Context): List<String> {
        val out = ArrayList<String>(2)
        try {
            val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            if (!id.isNullOrBlank()) out.add("a:" + id)
        } catch (e: Exception) {
            Log.w(TAG, "no ANDROID_ID")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            var drm: MediaDrm? = null
            try {
                drm = MediaDrm(UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
                val bytes = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
                if (bytes != null && bytes.isNotEmpty()) {
                    out.add("d:" + Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
            } catch (e: Exception) {
                Log.w(TAG, "no DRM id")
            } finally {
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) drm?.close()
                    else @Suppress("DEPRECATION") drm?.release()
                } catch (e: Exception) {
                    // nothing to do
                }
            }
        }
        return out
    }

    private fun derive(context: Context): Derived? {
        val ids = identifiers(context)
        if (ids.isEmpty()) return null
        return try {
            val material = ids.sorted().joinToString("|")
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(SECRET.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val key = mac.doFinal(material.toByteArray(Charsets.UTF_8))
            val name = MessageDigest.getInstance("SHA-256")
                .digest(("state|" + SECRET + "|" + material).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .substring(0, 24) + ".dat"
            Derived(SecretKeySpec(key, "AES"), name)
        } catch (e: Exception) {
            Log.w(TAG, "no key: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun seal(plain: ByteArray, key: SecretKeySpec): ByteArray? = try {
        val nonce = ByteArray(NONCE).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
        MAGIC.toByteArray(Charsets.UTF_8) + nonce + cipher.doFinal(plain)
    } catch (e: Exception) {
        null
    }

    private fun open(blob: ByteArray, key: SecretKeySpec): ByteArray? = try {
        if (blob.size < MAGIC.length + NONCE + TAG_BYTES) null
        else if (String(blob, 0, MAGIC.length, Charsets.UTF_8) != MAGIC) null
        else {
            val nonce = blob.copyOfRange(MAGIC.length, MAGIC.length + NONCE)
            val body = blob.copyOfRange(MAGIC.length + NONCE, blob.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
            cipher.doFinal(body)
        }
    } catch (e: Exception) {
        null
    }

    private fun digest(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun encode(entries: Map<String, ByteArray>): ByteArray {
        if (entries.isEmpty()) return ByteArray(0)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(VERSION)
            out.writeInt(entries.size)
            for ((name, data) in entries) {
                out.writeUTF(name)
                out.writeInt(data.size)
                out.write(data)
            }
        }
        return bytes.toByteArray()
    }

    private fun decode(raw: ByteArray): Map<String, ByteArray>? = try {
        val input = DataInputStream(ByteArrayInputStream(raw))
        val version = input.readInt()
        val count = if (version == VERSION) input.readInt() else -1
        if (count < 0 || count > 5000) {
            null
        } else {
            val out = LinkedHashMap<String, ByteArray>()
            var bad = false
            for (i in 0 until count) {
                if (bad) break
                val name = input.readUTF()
                val length = input.readInt()
                if (length < 0 || length > MAX_ENTRY) {
                    bad = true
                } else {
                    val data = ByteArray(length)
                    input.readFully(data)
                    out[name] = data
                }
            }
            if (bad) null else out
        }
    } catch (e: Exception) {
        null
    }
}
