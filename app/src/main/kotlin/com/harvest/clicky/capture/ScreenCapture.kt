package com.harvest.clicky.capture

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.DisplayMetrics
import com.harvest.clicky.model.ScreenshotResult
import com.harvest.clicky.util.CoordinateHelper
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Grabs a single frame from [MediaProjection] on demand — the Android equivalent of
 * ScreenCaptureService.cs's GDI CaptureAll(). Android only ever has one real display
 * (no multi-monitor), so this always returns at most one ScreenshotResult.
 */
class ScreenCapture(private val projection: MediaProjection, private val metrics: DisplayMetrics) {

    private val thread = HandlerThread("screen-capture").apply { start() }
    private val handler = Handler(thread.looper)

    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    val width: Int get() = metrics.widthPixels
    val height: Int get() = metrics.heightPixels

    init {
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "clicky-capture", width, height, metrics.densityDpi,
            android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        )
    }

    /** Blocks (briefly) waiting for the next frame. Returns null if capture failed. */
    fun captureBitmap(): Bitmap? {
        val reader = imageReader ?: return null
        val latch = CountDownLatch(1)
        var bitmap: Bitmap? = null

        reader.setOnImageAvailableListener({ r ->
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width

                val bmp = Bitmap.createBitmap(
                    width + rowPadding / pixelStride, height, Bitmap.Config.ARGB_8888
                )
                bmp.copyPixelsFromBuffer(buffer)
                bitmap = if (rowPadding == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, width, height)
            } finally {
                image.close()
                latch.countDown()
            }
        }, handler)

        latch.await(2, TimeUnit.SECONDS)
        return bitmap
    }

    /** Captures the current screen and returns it as a single-entry list, JPEG-encoded. */
    fun captureAll(): List<ScreenshotResult> {
        val bmp = captureBitmap() ?: return emptyList()
        val base64 = bitmapToBase64Jpeg(bmp, quality = 70)
        return listOf(ScreenshotResult(base64, bmp.width, bmp.height, "Screen"))
    }

    /** Captures and downscales to Claude's Computer Use resolution for precise pointing. */
    fun captureResizedForComputerUse(): ScreenshotResult? {
        val bmp = captureBitmap() ?: return null
        val (cuW, cuH) = CoordinateHelper.detectComputerUseResolution(bmp.width, bmp.height)
        val resized = Bitmap.createScaledBitmap(bmp, cuW, cuH, true)
        val base64 = bitmapToBase64Jpeg(resized, quality = 70)
        return ScreenshotResult(base64, cuW, cuH, "Screen")
    }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap, quality: Int): String {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)
        return Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
    }

    fun release() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        thread.quitSafely()
    }
}
