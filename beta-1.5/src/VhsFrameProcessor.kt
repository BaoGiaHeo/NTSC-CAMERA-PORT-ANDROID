package com.ntscandroid.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Final CPU-side camera composition:
 * NTSCRT filter -> crop zoom -> fisheye remap -> Night Vision grade -> OSD.
 * OSD is deliberately drawn last, after every image effect.
 */
class VhsFrameProcessor(context: Context) {
    private val appContext = context.applicationContext
    private var source: Bitmap? = null
    private var output: Bitmap? = null
    private var width = 0
    private var height = 0
    private var smoothZoom = 1f

    private var remapWidth = 0
    private var remapHeight = 0
    private var fisheyeMap = IntArray(0)
    private var inputPixels = IntArray(0)
    private var outputPixels = IntArray(0)

    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val nightPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        val matrix = ColorMatrix(floatArrayOf(
            0.138f, 0.465f, 0.047f, 0f, 150f,
            0.138f, 0.465f, 0.047f, 0f, 173f,
            0.090f, 0.303f, 0.031f, 0f, 140f,
            0f, 0f, 0f, 1f, 0f
        ))
        colorFilter = ColorMatrixColorFilter(matrix)
    }

    private val textTypeface: Typeface = try {
        Typeface.createFromAsset(appContext.assets, "fonts/VCR_OSD_MONO_1.001.ttf")
    } catch (_: Exception) {
        Typeface.create("monospace", Typeface.BOLD)
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = textTypeface
        textAlign = Paint.Align.LEFT
        style = Paint.Style.FILL
        isSubpixelText = true
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = textTypeface
        textAlign = Paint.Align.LEFT
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    @Synchronized
    fun processInPlace(
        rgba: ByteBuffer,
        w: Int,
        h: Int,
        targetZoom: Float,
        fisheyeEnabled: Boolean,
        nightVision: Boolean,
        osdMode: Int,
        recording: Boolean,
        recordingStartedAtMs: Long
    ) {
        if (w <= 0 || h <= 0 || rgba.capacity() < w * h * 4) return
        ensureBitmaps(w, h)
        val src = source ?: return
        val dst = output ?: return

        rgba.clear()
        src.copyPixelsFromBuffer(rgba)

        val target = targetZoom.coerceIn(1f, 10f)
        smoothZoom += (target - smoothZoom) * 0.22f
        if (abs(target - smoothZoom) < 0.0015f) smoothZoom = target

        // First crop/zoom the camera image. Fisheye then operates on this
        // cropped image, so the T/W rocker and lens distortion stay coupled.
        val canvas = Canvas(dst)
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.scale(smoothZoom, smoothZoom, w / 2f, h / 2f)
        canvas.drawBitmap(src, 0f, 0f, imagePaint)
        canvas.restore()

        if (fisheyeEnabled) applyFisheye(dst, w, h)

        // Night Vision is a separate image grade, never a Flash state.
        if (nightVision) {
            val graded = Canvas(dst)
            val overlay = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = nightPaint.colorFilter }
            val copy = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(copy).drawBitmap(dst, 0f, 0f, imagePaint)
            graded.drawBitmap(copy, 0f, 0f, overlay)
            copy.recycle()
        }

        // OSD is the final layer. It is not warped by fisheye or modified by
        // NTSCRT/NTSC filters, and remains visible in preview, photos and MP4.
        if (osdMode != OSD_OFF) drawOsd(Canvas(dst), w, h, osdMode, recording, recordingStartedAtMs)

        rgba.clear()
        dst.copyPixelsToBuffer(rgba)
        rgba.position(0)
    }

    private fun ensureBitmaps(w: Int, h: Int) {
        if (w == width && h == height && source != null && output != null) return
        source?.recycle()
        output?.recycle()
        source = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        width = w
        height = h
        smoothZoom = 1f
        remapWidth = 0
        remapHeight = 0
        fisheyeMap = IntArray(0)
        inputPixels = IntArray(0)
        outputPixels = IntArray(0)
    }

    /**
     * Barrel/fisheye remap with a corner-normalized radius. The mapping keeps
     * all four corners inside the source texture, avoiding black wedges and
     * edge wrap. The map is cached per frame size.
     */
    private fun applyFisheye(bitmap: Bitmap, w: Int, h: Int) {
        ensureFisheyeMap(w, h)
        val count = w * h
        bitmap.getPixels(inputPixels, 0, w, 0, 0, w, h)
        for (i in 0 until count) outputPixels[i] = inputPixels[fisheyeMap[i]]
        bitmap.setPixels(outputPixels, 0, w, 0, 0, w, h)
    }

    private fun ensureFisheyeMap(w: Int, h: Int) {
        if (remapWidth == w && remapHeight == h && fisheyeMap.size == w * h) return

        val count = w * h
        fisheyeMap = IntArray(count)
        inputPixels = IntArray(count)
        outputPixels = IntArray(count)

        val cx = (w - 1) * 0.5f
        val cy = (h - 1) * 0.5f
        val rx = cx.coerceAtLeast(1f)
        val ry = cy.coerceAtLeast(1f)
        val strength = 0.12f
        val cornerNormalization = 1f / (1f + strength * 2f)

        var index = 0
        for (y in 0 until h) {
            val ny = (y - cy) / ry
            for (x in 0 until w) {
                val nx = (x - cx) / rx
                val radiusSquared = nx * nx + ny * ny
                val radial = (1f + strength * radiusSquared) * cornerNormalization
                val sx = (cx + nx * rx * radial).roundToInt().coerceIn(0, w - 1)
                val sy = (cy + ny * ry * radial).roundToInt().coerceIn(0, h - 1)
                fisheyeMap[index++] = sy * w + sx
            }
        }
        remapWidth = w
        remapHeight = h
    }

    private fun drawOsd(canvas: Canvas, w: Int, h: Int, mode: Int, recording: Boolean, startedAtMs: Long) {
        val save = canvas.save()
        canvas.scale(w / 960f, h / 720f)

        val now = Date()
        val date = SimpleDateFormat("MMM dd ''yy", Locale.US).format(now).uppercase(Locale.US)
        val time = SimpleDateFormat("a  h:mm", Locale.US).format(now).uppercase(Locale.US)
        drawOutlined(canvas, date, 596f, 588f, 38f, Color.WHITE, Paint.Align.LEFT)
        drawOutlined(canvas, time, 650f, 642f, 38f, Color.WHITE, Paint.Align.LEFT)

        if (mode == OSD_FULL) {
            drawCassette(canvas)
            drawBattery(canvas)
            drawOutlined(canvas, "TBC", 92f, 158f, 42f, 0xFF82E99A.toInt(), Paint.Align.LEFT)
            drawOutlined(canvas, "LP", 866f, 104f, 42f, Color.WHITE, Paint.Align.RIGHT)
            val elapsed = if (recording && startedAtMs > 0L) {
                ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
            } else 0L
            val timer = String.format(
                Locale.US, "%d:%02d:%02d",
                elapsed / 3600L, (elapsed / 60L) % 60L, elapsed % 60L
            )
            drawOutlined(canvas, timer, 866f, 158f, 38f, Color.WHITE, Paint.Align.RIGHT)
            if (recording && (System.currentTimeMillis() / 500L) % 2L == 0L) {
                drawOutlined(canvas, "● REC", 228f, 104f, 23f, 0xFFFF5656.toInt(), Paint.Align.LEFT)
            }
        }
        canvas.restoreToCount(save)
    }

    private fun drawCassette(canvas: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        p.color = 0xFFF4F4F4.toInt()
        canvas.drawRoundRect(RectF(88f, 76f, 146f, 108f), 3f, 3f, p)
        p.color = 0xFF111111.toInt()
        canvas.drawCircle(106f, 92f, 8f, p)
        canvas.drawCircle(128f, 92f, 8f, p)
    }

    private fun drawBattery(canvas: Canvas) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        p.color = 0xFFF4F4F4.toInt()
        canvas.drawRect(164f, 80f, 207f, 104f, p)
        canvas.drawRect(207f, 86f, 212f, 98f, p)
        p.color = 0xFF111111.toInt()
        canvas.drawRect(168f, 84f, 203f, 100f, p)
        p.color = 0xFFF4F4F4.toInt()
        canvas.drawRect(171f, 87f, 180f, 97f, p)
        canvas.drawRect(184f, 87f, 193f, 97f, p)
        canvas.drawRect(197f, 87f, 200f, 97f, p)
    }

    private fun drawOutlined(canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align) {
        strokePaint.textSize = size
        strokePaint.textAlign = align
        strokePaint.strokeWidth = maxOf(2.8f, size * 0.095f)
        strokePaint.color = 0xFF141414.toInt()
        canvas.drawText(value, x + 1f, y + 2f, strokePaint)
        textPaint.textSize = size
        textPaint.textAlign = align
        textPaint.color = color
        canvas.drawText(value, x, y, textPaint)
    }

    fun release() {
        synchronized(this) {
            source?.recycle()
            source = null
            output?.recycle()
            output = null
            width = 0
            height = 0
            fisheyeMap = IntArray(0)
            inputPixels = IntArray(0)
            outputPixels = IntArray(0)
            remapWidth = 0
            remapHeight = 0
        }
    }

    companion object {
        const val OSD_FULL = 1
        const val OSD_DATE_TIME = 2
        const val OSD_OFF = 0
    }
}
