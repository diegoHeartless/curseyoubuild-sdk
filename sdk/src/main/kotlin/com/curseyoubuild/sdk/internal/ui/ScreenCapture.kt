package com.curseyoubuild.sdk.internal.ui

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import com.curseyoubuild.protocol.CybError
import com.curseyoubuild.protocol.CybToolException
import com.curseyoubuild.sdk.internal.MainThread
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Screen capture through [PixelCopy], so dialogs, Compose and SurfaceView content are included. */
internal object ScreenCapture {

    class Capture(val bytes: ByteArray, val width: Int, val height: Int, val format: String, val mimeType: String)

    fun capture(
        activity: Activity,
        maxWidth: Int = 1280,
        maxHeight: Int = 2560,
        format: String = "png",
        quality: Int = 80,
    ): Capture {
        val decor = activity.window?.decorView
            ?: throw CybToolException(CybError.NO_ACTIVITY, "the current activity has no window")
        if (decor.width <= 0 || decor.height <= 0) {
            throw CybToolException(CybError.NO_ACTIVITY, "the window has no size yet")
        }

        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        val latch = CountDownLatch(1)
        val result = intArrayOf(PixelCopy.ERROR_UNKNOWN)

        MainThread.post {
            runCatching {
                PixelCopy.request(
                    activity.window,
                    bitmap,
                    { copyResult ->
                        result[0] = copyResult
                        latch.countDown()
                    },
                    Handler(Looper.getMainLooper()),
                )
            }.onFailure {
                latch.countDown()
            }
        }

        if (!latch.await(8, TimeUnit.SECONDS)) {
            bitmap.recycle()
            throw CybToolException(CybError.TIMEOUT, "the window did not produce a frame within 8s")
        }
        if (result[0] != PixelCopy.SUCCESS) {
            bitmap.recycle()
            throw CybToolException(
                CybError.TOOL_FAILED,
                "PixelCopy failed with code ${result[0]} (the app may be backgrounded or use FLAG_SECURE)",
            )
        }

        val scaled = scaleToFit(bitmap, maxWidth, maxHeight)
        if (scaled !== bitmap) bitmap.recycle()

        val output = ByteArrayOutputStream(256 * 1024)
        val isPng = !format.equals("jpeg", ignoreCase = true) && !format.equals("jpg", ignoreCase = true)
        val compressed = scaled.compress(
            if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
            if (isPng) 100 else quality.coerceIn(30, 100),
            output,
        )
        val bytes = output.toByteArray()
        val width = scaled.width
        val height = scaled.height
        scaled.recycle()

        if (!compressed || bytes.isEmpty()) {
            throw CybToolException(CybError.TOOL_FAILED, "the captured bitmap could not be encoded")
        }
        return Capture(
            bytes = bytes,
            width = width,
            height = height,
            format = if (isPng) "png" else "jpeg",
            mimeType = if (isPng) "image/png" else "image/jpeg",
        )
    }

    private fun scaleToFit(bitmap: Bitmap, maxWidth: Int, maxHeight: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxWidth && height <= maxHeight) return bitmap

        val ratio = minOf(maxWidth.toFloat() / width, maxHeight.toFloat() / height)
        val targetWidth = (width * ratio).toInt().coerceAtLeast(1)
        val targetHeight = (height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
    }
}
