/*
 * SPDX-License-Identifier: GPL-3.0-only
 */

package com.fredapp.watchdevtools

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

private const val MATRIX_BG_FRAME_MS = 80L
private const val EASTER_EGG_DURATION_MS = 1_400L
private const val CRT_COLLAPSE_DURATION_MS = 900L
private const val MATRIX_GLYPHS = "01アイウエオカキクケコサシスセソ7A9F"
private val MATRIX_GLYPH_STRINGS = Array(MATRIX_GLYPHS.length) { MATRIX_GLYPHS[it].toString() }
private val CYBERPUNK_GLITCH_COLORS = intArrayOf(
    0xFF00F0FF.toInt(),
    0xFFFF2A85.toInt(),
    0xFFFFE600.toInt(),
)

/**
 * Subtle low-FPS (~12.5 fps) Matrix rain drawn behind translucent cards only while the
 * Matrix theme is active, the Activity is resumed, and system animations are enabled.
 */
internal class MatrixRainBackgroundView(context: Context) : View(context) {
    private val startMs = SystemClock.uptimeMillis()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            11f,
            resources.displayMetrics,
        )
    }
    private var running = false
    private val frameTick = Runnable {
        if (running) invalidate()
    }

    fun start() {
        if (running) return
        running = true
        invalidate()
    }

    fun stop() {
        running = false
        removeCallbacks(frameTick)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!running) return
        val elapsed = SystemClock.uptimeMillis() - startMs
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val cols = 13
        val colW = w / cols
        val step = paint.textSize * 1.25f
        val cycleH = h + step * 6
        val tick = (elapsed / 120L).toInt()
        for (c in 0 until cols) {
            val speed = 0.085f + (c * 29 % 7) * 0.015f
            val headY = ((elapsed * speed + c * 91f) % cycleH) - step * 2
            for (t in 0..4) {
                val y = headY - t * step
                if (y < -step || y > h + step) continue
                val glyphIdx = (tick + c * 5 + t * 11) and 0x1F
                val ch = MATRIX_GLYPH_STRINGS[glyphIdx % MATRIX_GLYPH_STRINGS.size]
                paint.color = if (t == 0) 0xFFE8FFF0.toInt() else 0xFF00E676.toInt()
                paint.alpha = if (t == 0) 170 else (84 - t * 16).coerceAtLeast(18)
                canvas.drawText(ch, c * colW + colW * 0.25f, y, paint)
            }
        }
        postDelayed(frameTick, MATRIX_BG_FRAME_MS)
    }
}

/**
 * One-shot non-interactive Canvas effect allocated only on 7-tap unlock and detached immediately
 * on finish so idle CPU/RAM cost stays zero.
 */
@SuppressLint("ViewConstructor")
internal class EasterEggOverlayView(
    context: Context,
    private val theme: AppTheme,
    private val message: String,
    private val onFinished: () -> Unit,
) : View(context) {
    private val startMs = SystemClock.uptimeMillis()
    private val durationMs =
        if (theme == AppTheme.DEFAULT) CRT_COLLAPSE_DURATION_MS else EASTER_EGG_DURATION_MS
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            13f,
            resources.displayMetrics,
        )
    }
    private val scrimPaint = Paint()
    private val crtPaint = Paint().apply { color = 0xFFFFFFFF.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            12f,
            resources.displayMetrics,
        )
    }
    private var stopped = false

    fun stop() {
        stopped = true
    }

    override fun onDraw(canvas: Canvas) {
        if (stopped) return
        val elapsed = SystemClock.uptimeMillis() - startMs
        if (elapsed >= durationMs) {
            stopped = true
            post(onFinished)
            return
        }
        val progress = (elapsed.toFloat() / durationMs).coerceIn(0f, 1f)
        val alphaScale = if (progress > 0.7f) (1f - progress) / 0.3f else 1f
        val w = width.toFloat()
        val h = height.toFloat()
        val cy = h / 2f

        when (theme) {
            AppTheme.MATRIX -> {
                val cols = 14
                val colW = w / cols
                val step = paint.textSize * 1.15f
                for (c in 0 until cols) {
                    val speed = 0.7f + (c * 37 % 10) * 0.08f
                    val headY = ((elapsed * 0.42f * speed + c * 67f) % (h + step * 6)) - step * 2
                    for (t in 0..5) {
                        val y = headY - t * step
                        if (y < -step || y > h + step) continue
                        val glyphIdx = ((elapsed / 70L).toInt() + c * 7 + t * 13) and 0x1F
                        val ch = MATRIX_GLYPH_STRINGS[glyphIdx % MATRIX_GLYPH_STRINGS.size]
                        paint.color = if (t == 0) 0xFFD7FFE2.toInt() else 0xFF00E676.toInt()
                        paint.alpha = (((1f - t / 6f) * 210f) * alphaScale).toInt().coerceIn(0, 255)
                        canvas.drawText(ch, c * colW + colW * 0.2f, y, paint)
                    }
                }
            }

            AppTheme.CYBERPUNK -> {
                val tick = (elapsed / 60L).toInt()
                for (i in 0 until 8) {
                    val seed = tick * 31 + i * 17
                    val y = ((seed * 53) % height.coerceAtLeast(1)).toFloat()
                    val barH = (4 + (seed % 10)).toFloat()
                    val x = ((seed * 29) % (width / 2).coerceAtLeast(1)).toFloat()
                    val barW = w * (0.35f + (seed % 5) * 0.12f)
                    paint.color = CYBERPUNK_GLITCH_COLORS[i % CYBERPUNK_GLITCH_COLORS.size]
                    paint.alpha = (165f * alphaScale).toInt().coerceIn(0, 255)
                    canvas.drawRect(x, y, (x + barW).coerceAtMost(w), y + barH, paint)
                }
            }

            AppTheme.DEFAULT -> {
                scrimPaint.color = 0xFF000000.toInt()
                scrimPaint.alpha = (220f * alphaScale).toInt().coerceIn(0, 255)
                canvas.drawRect(0f, 0f, w, h, scrimPaint)
                crtPaint.alpha = (235f * alphaScale).toInt().coerceIn(0, 255)
                when {
                    progress < 0.35f -> {
                        val t = progress / 0.35f
                        val halfH = maxOf(1.5f, cy * (1f - t))
                        canvas.drawRect(0f, cy - halfH, w, cy + halfH, crtPaint)
                    }

                    progress < 0.55f -> {
                        val t = (progress - 0.35f) / 0.20f
                        val halfW = maxOf(3f, (w / 2f) * (1f - t))
                        canvas.drawRect(w / 2f - halfW, cy - 1.5f, w / 2f + halfW, cy + 1.5f, crtPaint)
                    }
                }
            }
        }

        val bandH = textPaint.textSize * 2.4f
        scrimPaint.color = 0xFF000000.toInt()
        scrimPaint.alpha = (195f * alphaScale).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, cy - bandH / 2f, w, cy + bandH / 2f, scrimPaint)
        textPaint.color = when (theme) {
            AppTheme.MATRIX -> 0xFFE8FFF0.toInt()
            AppTheme.CYBERPUNK -> 0xFF00F0FF.toInt()
            AppTheme.DEFAULT -> 0xFFF1F3F4.toInt()
        }
        textPaint.alpha = (255f * alphaScale).toInt().coerceIn(0, 255)
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(message, w / 2f, baseline, textPaint)
        postInvalidateOnAnimation()
    }
}

/**
 * Static CRT overlay (scanlines + edge vignette) drawn on top of the content while the
 * Matrix theme is active. Shaders are built in [onBoundsChange] so [draw] stays allocation-free
 * and touch-transparent.
 */
internal class CrtOverlayDrawable : Drawable() {
    private val linePaint = Paint().apply {
        val pattern = Bitmap.createBitmap(1, 4, Bitmap.Config.ARGB_8888).apply {
            setPixel(0, 0, 0x14000000)
        }
        shader = BitmapShader(pattern, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
    private val vignettePaint = Paint()

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        val fw = bounds.width().toFloat()
        val fh = bounds.height().toFloat()
        if (fw <= 0f || fh <= 0f) {
            vignettePaint.shader = null
            return
        }
        vignettePaint.shader = RadialGradient(
            fw / 2f,
            fh / 2f,
            maxOf(fw, fh) * 0.75f,
            0x00000000,
            0x55000000,
            Shader.TileMode.CLAMP,
        )
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width()
        val h = bounds.height()
        if (w <= 0 || h <= 0) return
        val fw = w.toFloat()
        val fh = h.toFloat()
        canvas.drawRect(0f, 0f, fw, fh, linePaint)
        if (vignettePaint.shader != null) {
            canvas.drawRect(0f, 0f, fw, fh, vignettePaint)
        }
    }

    override fun setAlpha(alpha: Int) {
        linePaint.alpha = alpha
        vignettePaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        linePaint.colorFilter = colorFilter
        vignettePaint.colorFilter = colorFilter
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private const val AURORA_FRAME_MS = 100L

/**
 * Low-FPS (~10 fps) drifting aurora for the Cyberpunk theme: three soft radial blobs
 * (cyan / magenta / yellow) moving on slow Lissajous paths behind translucent cards.
 * Same lifecycle rules as the Matrix rain: only while resumed with animations enabled.
 */
internal class CyberpunkAuroraBackgroundView(context: Context) : View(context) {
    private val startMs = SystemClock.uptimeMillis()
    private val blobColors = intArrayOf(
        0x3300F0FF.toInt(),
        0x33FF2A85.toInt(),
        0x22FFE600.toInt(),
    )
    // Preallocated unit-radius shaders centered at the origin; each frame only
    // translates/scales the canvas, so onDraw performs zero allocations.
    private val paints = blobColors.map { color ->
        Paint().apply {
            shader = RadialGradient(0f, 0f, 1f, color, 0x00000000, Shader.TileMode.CLAMP)
        }
    }
    private val centers = FloatArray(blobColors.size * 3)
    private var running = false
    private val frameTick = Runnable { if (running) invalidate() }

    fun start() {
        if (running) return
        running = true
        invalidate()
    }

    fun stop() {
        running = false
        removeCallbacks(frameTick)
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!running) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val t = (SystemClock.uptimeMillis() - startMs) / 1000f
        centers[0] = w * (0.5f + 0.35f * sin(t * 0.31f))
        centers[1] = h * (0.35f + 0.25f * cos(t * 0.23f))
        centers[2] = w * 0.55f
        centers[3] = w * (0.5f + 0.35f * sin(t * 0.19f + 2.1f))
        centers[4] = h * (0.65f + 0.25f * sin(t * 0.27f))
        centers[5] = w * 0.50f
        centers[6] = w * (0.5f + 0.30f * cos(t * 0.13f + 4.2f))
        centers[7] = h * (0.50f + 0.30f * cos(t * 0.17f + 1.3f))
        centers[8] = w * 0.45f
        for (i in paints.indices) {
            canvas.save()
            canvas.translate(centers[i * 3], centers[i * 3 + 1])
            canvas.scale(centers[i * 3 + 2], centers[i * 3 + 2])
            canvas.drawRect(-1f, -1f, 1f, 1f, paints[i])
            canvas.restore()
        }
        postDelayed(frameTick, AURORA_FRAME_MS)
    }
}
