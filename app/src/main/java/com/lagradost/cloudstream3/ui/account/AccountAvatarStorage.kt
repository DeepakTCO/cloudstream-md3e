package com.lagradost.cloudstream3.ui.account

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.annotation.WorkerThread
import com.lagradost.cloudstream3.mvvm.logError
import java.io.File
import java.io.FileOutputStream

/**
 * Persists custom gallery / local-storage profile avatars inside app-private storage
 * (`filesDir/profile_avatars/`) so profile pictures stay crisp and never break when
 * temporary picker URI grants expire.
 */
object AccountAvatarStorage {
    private const val DIR_NAME = "profile_avatars"
    private const val MAX_DIM_PX = 512

    @WorkerThread
    fun copyFromUri(context: Context, uri: Uri, keyIndex: Int): String? {
        val appContext = context.applicationContext
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            appContext.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, bounds)
            }
            val srcMax = maxOf(bounds.outWidth, bounds.outHeight)
            var sampleSize = 1
            while (srcMax / (sampleSize * 2) >= MAX_DIM_PX) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, decodeOpts)
            } ?: return null

            val scaled = if (decoded.width > MAX_DIM_PX || decoded.height > MAX_DIM_PX) {
                val scale = MAX_DIM_PX.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
                val w = (decoded.width * scale).toInt().coerceAtLeast(1)
                val h = (decoded.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, w, h, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val dir = File(appContext.filesDir, DIR_NAME).apply { mkdirs() }
            val outFile = File(dir, "avatar_${keyIndex}_${System.currentTimeMillis()}.jpg")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
            scaled.recycle()
            outFile.toURI().toString()
        } catch (t: Throwable) {
            logError(t)
            // Best-effort fallback to persistent URI grant if decoding/copying fails.
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                uri.toString()
            }.getOrNull()
        }
    }
}
