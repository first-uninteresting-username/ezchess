package de.ezchess

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock

/**
 * Mirrors the screen into an ImageReader and hands out the latest frame on demand.
 *
 * Frames are received on a thread of their own: board detection can take seconds on a phone's
 * little cores, and if it shared a thread with the frame callback, every frame handed out
 * afterwards would show the screen as it was before the search started.
 */
class Capturer(projection: MediaProjection, val w: Int, val h: Int, dpi: Int) {
    private val frameThread = HandlerThread("ezchess-frames").apply { start() }
    private val handler = Handler(frameThread.looper)
    private val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
    private val display: VirtualDisplay
    private var held: Image? = null
    @Volatile var frameTime = 0L; private set
    @Volatile var frameCount = 0L; private set
    private var bmp: Bitmap? = null
    private var pixels = IntArray(w * h)

    init {
        reader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (e: IllegalStateException) { null }
            if (img != null) synchronized(this) {
                held?.close(); held = img; frameTime = SystemClock.uptimeMillis(); frameCount++
            }
        }, handler)
        display = projection.createVirtualDisplay("ezchess", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)!!
    }

    /** Latest screen content as ARGB pixels (the returned array is reused between calls). */
    @Synchronized
    fun grab(): Img? {
        val img = held ?: return null
        val plane = img.planes[0]
        val rowPx = plane.rowStride / plane.pixelStride
        var b = bmp
        if (b == null || b.width != rowPx) { b = Bitmap.createBitmap(rowPx, h, Bitmap.Config.ARGB_8888); bmp = b }
        plane.buffer.rewind()
        b.copyPixelsFromBuffer(plane.buffer)
        b.getPixels(pixels, 0, w, 0, 0, w, h)
        return Img(pixels, w, h)
    }

    fun release() {
        display.release()
        synchronized(this) { held?.close(); held = null }
        reader.close()
        frameThread.quitSafely()
    }
}
