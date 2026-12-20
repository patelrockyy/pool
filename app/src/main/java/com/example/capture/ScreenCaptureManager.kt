package com.example.capture

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import com.example.vision.PixelFrame
import kotlin.math.max

/**
 * Local MediaProjection screen capture manager.
 * Captures at half physical resolution for fast CV throughput and reports true realWidthPx/realHeightPx
 * so overlays always scale 1:1 with the actual screen.
 */
class ScreenCaptureManager(private val context: Context) {

    var realWidthPx: Int = 1080
        private set
    var realHeightPx: Int = 2400
        private set
    var captureWidthPx: Int = 540
        private set
    var captureHeightPx: Int = 1200
        private set

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null

    fun refreshDisplayMetrics() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = wm.maximumWindowMetrics.bounds
            realWidthPx = max(1, bounds.width())
            realHeightPx = max(1, bounds.height())
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            realWidthPx = max(1, metrics.widthPixels)
            realHeightPx = max(1, metrics.heightPixels)
        }
        captureWidthPx = max(360, realWidthPx / 2)
        captureHeightPx = max(360, realHeightPx / 2)
    }

    fun start(resultCode: Int, data: Intent, onProjectionStopped: () -> Unit): Boolean {
        refreshDisplayMetrics()
        val mgr = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = mgr.getMediaProjection(resultCode, data) ?: return false

        val thread = HandlerThread("PlatoCaptureThread").also { it.start() }
        val h = Handler(thread.looper)
        handlerThread = thread
        handler = h

        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                onProjectionStopped()
            }
        }, h)

        val densityDpi = context.resources.displayMetrics.densityDpi
        val reader = ImageReader.newInstance(
            captureWidthPx,
            captureHeightPx,
            PixelFormat.RGBA_8888,
            2
        )
        val display = projection.createVirtualDisplay(
            "PlatoPoolCapture",
            captureWidthPx,
            captureHeightPx,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            h
        )

        mediaProjection = projection
        imageReader = reader
        virtualDisplay = display
        return true
    }

    /**
     * Reads the latest frame as a pure-Kotlin PixelFrame, properly removing rowStride padding
     * and recycling all bitmaps immediately in finally.
     */
    fun captureLatestFrame(): PixelFrame? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: IllegalStateException) {
            null
        } ?: return null

        var paddedBitmap: Bitmap? = null
        var exactBitmap: Bitmap? = null
        try {
            val plane = image.planes.firstOrNull() ?: return null
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val paddedWidth = image.width + if (pixelStride > 0) rowPadding / pixelStride else 0

            paddedBitmap = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            paddedBitmap.copyPixelsFromBuffer(buffer)

            exactBitmap = if (paddedWidth != image.width) {
                Bitmap.createBitmap(paddedBitmap, 0, 0, image.width, image.height)
            } else {
                paddedBitmap
            }

            val pixels = IntArray(image.width * image.height)
            exactBitmap.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            return PixelFrame(image.width, image.height, pixels)
        } catch (_: Exception) {
            return null
        } finally {
            if (exactBitmap != null && exactBitmap !== paddedBitmap) {
                exactBitmap.recycle()
            }
            paddedBitmap?.recycle()
            image.close()
        }
    }

    fun stop() {
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
        handlerThread?.quitSafely()
        handlerThread = null
        handler = null
    }
}
