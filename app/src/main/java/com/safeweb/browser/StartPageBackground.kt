package com.safeweb.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileOutputStream

/**
 * The one image he picked for the start page.
 *
 * Stored as a downscaled JPEG in app-private storage, so the page loads a single local file:
 * nothing is decoded at startup beyond the picture the start page itself draws. The pick is
 * decoded once, here, and the original is never copied.
 */
object StartPageBackground {

    private const val TAG = "StartPageBackground"
    private const val NAME = "start-bg.jpg"

    /** Wide enough for a phone at 3x, small enough that the decode is cheap. */
    private const val MAX_WIDTH = 1080
    private const val QUALITY = 85

    fun file(context: Context): File = File(context.filesDir, NAME)

    /** Reads the picked image, downscales it and stores it. False when it cannot be read. */
    fun save(context: Context, uri: Uri): Boolean {
        return try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false

            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                    ?: return false
            val scaled = if (decoded.width > MAX_WIDTH) {
                Bitmap.createScaledBitmap(
                        decoded,
                        MAX_WIDTH,
                        (decoded.height.toFloat() * MAX_WIDTH / decoded.width).toInt().coerceAtLeast(1),
                        true)
            } else {
                decoded
            }
            FileOutputStream(file(context)).use { scaled.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "cannot store the start page image: ${t.message}")
            false
        }
    }

    fun clear(context: Context) {
        try {
            file(context).delete()
        } catch (t: Throwable) {
            Log.w(TAG, "cannot remove the start page image: ${t.message}")
        }
    }
}
