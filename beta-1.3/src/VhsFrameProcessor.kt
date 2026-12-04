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

/** Applies smooth crop zoom, pale-green Night Vision, and the VCR OSD to each RGBA frame.
 * The processed buffer is shared by preview, still-photo saving and video encoding.
 */
class VhsFrameProcessor(context: Context) {
    private val appContext = context.applicationContext
    private var source: Bitmap? = null
    private var output: Bitmap? = null
    private var width = 0
    private var height = 0
    private var smoothZoom = 1f
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val nightPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        // Raised pale green monochrome, never deep green.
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

        // Ease toward the held T/W target every camera frame. Filtered bitmap sampling avoids pixel-step jumps.
        val target = targetZoom.coerceIn(1f, 10f)
        smoothZoom += (target - smoothZoom) * 0.22f
        if (abs(target - smoothZoom) < 0.0015f) smoothZoom = target

        val canvas = Canvas(dst)
        canvas.drawColor(Color.BLACK)
        canvas.save()
        canvas.scale(smoothZoom, smoothZoom, w / 2f, h / 2f)
        canvas.drawBitmap(src, 0f, 0f, if (nightVision) nightPaint else imagePaint)
        canvas.restore()

        if (osdMode != OSD_OFF) drawOsd(canvas, w, h, osdMode, recording, recordingStartedAtMs)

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
            val elapsed = if (recording && startedAtMs > 0L) ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L) else 0L
            val timer = String.format(Locale.US, "%d:%02d:%02d", elapsed / 3600L, (elapsed / 60L) % 60L, elapsed % 60L)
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
            source?.recycle(); source = null
            output?.recycle(); output = null
            width = 0; height = 0
        }
    }

    companion object {
        const val OSD_FULL = 1
        const val OSD_DATE_TIME = 2
        const val OSD_OFF = 0
    }
}
