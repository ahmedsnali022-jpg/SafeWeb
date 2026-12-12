package com.safeweb.browser.policy

import android.content.ContentValues
import android.content.Context
import android.media.MediaDrm
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.util.Log
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The restore copy: one hidden file outside the app's data, encrypted and authenticated, found
 * again from the phone itself with nothing stored anywhere.
 *
 * Where it lives: a dot-directory under Documents, among the hidden files a phone already has,
 * with a name derived from the device identifiers and no extension. Nothing in the app prints
 * the path, the name or the folder, and nothing keeps a pointer to it: the name is recomputed
 * from the phone every time it is needed.
 *
 * How it is protected: AES-256-GCM, key = HMAC-SHA256 over the app's baked constant, keyed with
 * the device identifiers. The tag is checked on the way in, so a planted or edited file does
 * not open. It is bound to this phone and this signing key, not to the install, so a copy on
 * another phone is useless and a factory reset loses it.
 *
 * Fail closed: anything wrong (no file, no identifier, bad tag, older format) returns null, and
 * the caller comes up locked rather than with defaults.
 *
 * The honest ceiling: a file manager can find the folder and delete the file. It cannot read it,
 * and it cannot forge one. Deleting it is the bypass, and the device-owner lock is the answer to
 * that, not this class.
 */
object RestoreVault {

    private const val TAG = "RestoreVault"
    private const val SECRET = "safeweb-vault-v1-4c9a7b21e5d83f60"
    private const val FOLDER = ".cache-files"
    private const val MAGIC = "SWV1"
    private const val NONCE = 12
    private const val TAG_BYTES = 16

    /** The derived key and the file name for this phone, or null when it cannot be read. */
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
            val digest = MessageDigest.getInstance("SHA-256")
            val name = digest.digest(("name|" + SECRET + "|" + material).toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
                .substring(0, 24)
            Derived(SecretKeySpec(key, "AES"), name)
        } catch (e: Exception) {
            Log.w(TAG, "cannot derive a key: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun seal(plain: ByteArray, key: SecretKeySpec): ByteArray? = try {
        val nonce = ByteArray(NONCE).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BYTES * 8, nonce))
        val body = cipher.doFinal(plain)
        MAGIC.toByteArray(Charsets.UTF_8) + nonce + body
    } catch (e: Exception) {
        Log.w(TAG, "cannot seal: ${e.javaClass.simpleName}")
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
        Log.w(TAG, "vault did not open: ${e.javaClass.simpleName}")
        null
    }

    private fun collection(): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaStore.Downloads.EXTERNAL_CONTENT_URI
        else MediaStore.Files.getContentUri("external")

    /** Write the copy. False when this phone cannot hold one; never throws. */
    fun save(context: Context, plain: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val derived = derive(context) ?: return false
        val blob = seal(plain, derived.key) ?: return false
        return try {
            val resolver = context.contentResolver
            val folder = Environment.DIRECTORY_DOCUMENTS + "/" + FOLDER
            val where = MediaStore.MediaColumns.RELATIVE_PATH + "=?"
            resolver.delete(collection(), where, arrayOf("$folder/"))
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, derived.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(collection(), values) ?: return false
            resolver.openOutputStream(uri)?.use { it.write(blob) } ?: return false
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            true
        } catch (e: Exception) {
            Log.w(TAG, "cannot write the vault: ${e.javaClass.simpleName}")
            false
        }
    }

    /** Read the copy back. Null on anything wrong, which the caller treats as a locked start. */
    fun load(context: Context): ByteArray? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val derived = derive(context) ?: return null
        return try {
            val resolver = context.contentResolver
            val projection = arrayOf(MediaStore.MediaColumns._ID)
            val selection = MediaStore.MediaColumns.DISPLAY_NAME + "=?"
            resolver.query(collection(), projection, selection, arrayOf(derived.name), null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val uri = Uri.withAppendedPath(collection(), cursor.getLong(0).toString())
                val blob = resolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
                open(blob, derived.key)
            }
        } catch (e: Exception) {
            Log.w(TAG, "cannot read the vault: ${e.javaClass.simpleName}")
            null
        }
    }
}
