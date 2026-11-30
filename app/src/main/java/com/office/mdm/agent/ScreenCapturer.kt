package com.office.mdm.agent

import android.content.Context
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
import com.office.mdm.realMetrics
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.math.max
import kotlin.math.min

/** ผู้ชมหน้าจอ 1 ราย — รับเฟรม JPEG (ใช้ได้ทั้ง Admin app และ web browser) */
interface ScreenViewer {
    fun sendFrame(bytes: ByteArray)
}

/**
 * จับภาพหน้าจอด้วย MediaProjection -> ย่อ -> บีบอัด JPEG -> ส่งให้ผู้ชมที่กำลังดู
 * ส่งเฉพาะตอนหน้าจอเปลี่ยน และจำกัด ~12 fps เพื่อประหยัดแบตและเน็ต
 */
class ScreenCapturer(
    private val ctx: Context,
    private val mp: MediaProjection,
    private val onStopped: () -> Unit,
) {
    private val ht = HandlerThread("mdm-capture").apply { start() }
    private val handler = Handler(ht.looper)

    private var w = 0
    private var h = 0
    private var dpi = 0
    private var reader: ImageReader
    private var vd: VirtualDisplay? = null

    private var held: Image? = null          // ภาพล่าสุดตอนที่ยังไม่มีคนดู (ไม่ copy เพื่อประหยัด CPU)
    private var bmp: Bitmap? = null
    private var imgW = 0
    private var scratch: ByteBuffer? = null
    private var pending = false
    private var flushScheduled = false
    private var lastSent = 0L

    private val viewers = CopyOnWriteArraySet<ScreenViewer>()

    @Volatile var quality = 50
    @Volatile var intervalMs = 80L
    @Volatile private var released = false

    init {
        computeSize()
        reader = newReader()
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                if (!released) {
                    release()
                    onStopped()
                }
            }
        }, handler)
        vd = mp.createVirtualDisplay(
            "mdm-screen", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        )
        handler.postDelayed({ rotationCheck.run() }, 1000)
    }

    private fun computeSize() {
        val m = realMetrics(ctx)
        val scale = min(1f, 720f / min(m.widthPixels, m.heightPixels))
        w = ((m.widthPixels * scale).toInt() / 2) * 2
        h = ((m.heightPixels * scale).toInt() / 2) * 2
        dpi = m.densityDpi
    }

    private fun newReader(): ImageReader =
        ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ onImage(it) }, handler)
        }

    /** ตรวจการหมุนจอทุก 1 วินาที แล้วปรับขนาด virtual display ตาม */
    private val rotationCheck = object : Runnable {
        override fun run() {
            if (released) return
            val m = realMetrics(ctx)
            val landscapeNow = m.widthPixels > m.heightPixels
            if (landscapeNow != (w > h)) {
                computeSize()
                val old = reader
                reader = newReader()
                vd?.resize(w, h, dpi)
                vd?.surface = reader.surface
                held?.close(); held = null
                old.close()
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun onImage(r: ImageReader) {
        if (released || r !== reader) return
        val img = try { r.acquireLatestImage() } catch (e: Exception) { null } ?: return
        if (viewers.isEmpty()) {
            held?.close()
            held = img
            return
        }
        held?.close(); held = null
        try { copy(img) } finally { img.close() }
        scheduleFlush()
    }

    private fun copy(img: Image) {
        val plane = img.planes[0]
        val rowPx = plane.rowStride / plane.pixelStride
        var b = bmp
        if (b == null || b.width != rowPx || b.height != img.height) {
            b?.recycle()
            b = Bitmap.createBitmap(rowPx, img.height, Bitmap.Config.ARGB_8888)
            bmp = b
        }
        val buf = plane.buffer
        val need = plane.rowStride * img.height
        if (buf.remaining() >= need) {
            b!!.copyPixelsFromBuffer(buf)
        } else {
            var s = scratch
            if (s == null || s.capacity() < need) { s = ByteBuffer.allocateDirect(need); scratch = s }
            s!!.clear(); s.put(buf); s.position(0)
            b!!.copyPixelsFromBuffer(s)
        }
        imgW = img.width
        pending = true
    }

    private fun scheduleFlush() {
        if (flushScheduled || viewers.isEmpty()) return
        val delay = max(0L, lastSent + intervalMs - SystemClock.uptimeMillis())
        flushScheduled = true
        handler.postDelayed({ flushScheduled = false; flush() }, delay)
    }

    private fun flush() {
        if (!pending || viewers.isEmpty() || released) return
        val b = bmp ?: return
        val crop = if (b.width == imgW) b else Bitmap.createBitmap(b, 0, 0, imgW, b.height)
        val bos = ByteArrayOutputStream(64 * 1024)
        crop.compress(Bitmap.CompressFormat.JPEG, quality, bos)
        if (crop !== b) crop.recycle()
        pending = false
        lastSent = SystemClock.uptimeMillis()
        val bytes = bos.toByteArray()
        viewers.forEach { it.sendFrame(bytes) }  // บล็อกจนส่งเสร็จ = ปรับ fps ตามความเร็วเน็ตอัตโนมัติ
    }

    fun addViewer(s: ScreenViewer) {
        handler.post {
            viewers.add(s)
            held?.let { img -> try { copy(img) } finally { img.close() }; held = null }
            pending = bmp != null
            flush()
        }
    }

    fun removeViewer(s: ScreenViewer) {
        viewers.remove(s)
    }

    fun viewerCount() = viewers.size

    fun release() {
        if (released) return
        released = true
        handler.post {
            runCatching { vd?.release() }
            runCatching { held?.close() }
            runCatching { reader.close() }
            runCatching { mp.stop() }
            ht.quitSafely()
        }
    }
}
