package com.safeweb.browser.policy

import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.provider.Settings
import android.util.Base64
import android.util.Log
import java.security.MessageDigest
import java.util.UUID

/**
 * Which phone this is, in a form that survives Clear storage.
 *
 * The IMEI is not available to an ordinary app from Android 10, and the platform's own advice
 * is not to look for a way around that. Two identifiers do survive a data clear and are tied
 * to the phone:
 *
 *  - ANDROID_ID, a 64-bit value the platform scopes to the app signing key, the user and the
 *    device. It survives Clear storage and app updates signed with the same key, and it
 *    changes on a factory reset or if the APK signing key changes (developer.android.com,
 *    Settings.Secure#ANDROID_ID).
 *  - The DRM device unique identifier, established when the device is provisioned and
 *    described by the platform as a per-APK identifier (developer.android.com, MediaDrm
 *    PROPERTY_DEVICE_UNIQUE_ID and the unique-identifiers guide). Same story: it survives a
 *    data clear, and it belongs to the signing key.
 *
 * Neither is stored raw. What is stored is a SHA-256 of both, salted with a random value that
 * lives inside the signed lock file, so the stored value is only a label: it can say "this is
 * the same phone as before" and nothing else. The trust in a restored file comes from the
 * HMAC the lock state carries, not from this.
 */
object DeviceIdentity {

    private const val TAG = "DeviceIdentity"

    /** The raw device values, or an empty list when neither can be read. */
    private fun raw(context: Context): List<String> {
        val out = ArrayList<String>(2)
        try {
            val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            if (!id.isNullOrBlank()) out.add("android:$id")
        } catch (e: Exception) {
            Log.w(TAG, "no ANDROID_ID: ${e.javaClass.simpleName}")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
            var drm: MediaDrm? = null
            try {
                drm = MediaDrm(UUID.fromString("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"))
                val bytes = drm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
                if (bytes != null && bytes.isNotEmpty()) {
                    out.add("drm:" + Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
            } catch (e: Exception) {
                // A device without a DRM plugin still has ANDROID_ID, and one identifier is
                // enough for a label.
                Log.w(TAG, "no DRM id: ${e.javaClass.simpleName}")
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

    /**
     * A stable label for this phone under this signing key, or null when neither identifier
     * can be read. Salted and hashed, never the raw value.
     */
    fun fingerprint(context: Context, salt: ByteArray): String? {
        val parts = raw(context)
        if (parts.isEmpty()) return null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(salt)
            for (part in parts.sorted()) digest.update(part.toByteArray(Charsets.UTF_8))
            digest.digest().joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            null
        }
    }
}
