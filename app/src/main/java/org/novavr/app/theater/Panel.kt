/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.HandlerThread
import android.text.TextPaint
import android.text.TextUtils
import android.util.Log
import org.novavr.app.mirror.MirrorSource

/**
 * The in-headset user interface surface. Pages draw into a [Picture] on the
 * main thread; it is replayed on a worker, because posting a buffer can block
 * while the GL thread is paused.
 */
class Panel {
    private val thread = HandlerThread("ShineView-Panel").apply { start() }
    private val handler = Handler(thread.looper)
    val source = MirrorSource(handler).apply { setBufferSize(WIDTH, HEIGHT) }

    /** @return the places a mouse can point at. */
    fun render(draw: (Painter) -> Unit): List<Target> {
        val picture = Picture()
        val painter = Painter(picture.beginRecording(WIDTH, HEIGHT))
        draw(painter)
        picture.endRecording()
        handler.removeCallbacksAndMessages(RENDER)
        handler.postAtTime({
            try {
                val canvas = source.surface.lockHardwareCanvas()
                try {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    canvas.drawPicture(picture)
                } finally {
                    source.surface.unlockCanvasAndPost(canvas)
                }
            } catch (e: RuntimeException) { // surface released during shutdown
                Log.w("ShineView", "Panel frame dropped", e)
            }
        }, RENDER, 0)
        return painter.targets
    }

    fun release() {
        handler.post { source.release() }
        thread.quitSafely()
    }

    companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720
        private val RENDER = Any()
    }
}

/** A mouse target. [click] gets the horizontal position within it, 0..1. */
class Target(private val area: RectF, val hover: () -> Unit, val click: (Float) -> Unit) {
    fun contains(x: Float, y: Float) = area.contains(x, y)
    fun fraction(x: Float) = ((x - area.left) / area.width()).coerceIn(0f, 1f)
}

/** Large, high-contrast drawing helpers: each eye only gets about 800 pixels of screen width. */
class Painter(val canvas: Canvas) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    val targets = ArrayList<Target>()

    fun target(x: Float, y: Float, w: Float, h: Float, hover: () -> Unit = {}, click: (Float) -> Unit) {
        targets += Target(RectF(x, y, x + w, y + h), hover, click)
    }

    fun background(color: Int = BG) = canvas.drawColor(color)

    fun box(x: Float, y: Float, w: Float, h: Float, color: Int, radius: Float = 20f) {
        fill.color = color
        r.set(x, y, x + w, y + h)
        canvas.drawRoundRect(r, radius, radius, fill)
    }

    fun focusRing(x: Float, y: Float, w: Float, h: Float, radius: Float = 24f) {
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = 7f
        fill.color = ACCENT
        r.set(x - 5, y - 5, x + w + 5, y + h + 5)
        canvas.drawRoundRect(r, radius, radius, fill)
        fill.style = Paint.Style.FILL
    }

    /** Draws one line, ellipsised to [maxWidth]. [y] is the baseline. */
    fun text(
        text: String, x: Float, y: Float, size: Float, color: Int = TEXT,
        maxWidth: Float = Float.NaN, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT,
    ) {
        prepare(size, color, bold)
        textPaint.textAlign = align
        val room = when {
            !maxWidth.isNaN() -> maxWidth
            align == Paint.Align.LEFT -> Panel.WIDTH - x - 40f
            align == Paint.Align.RIGHT -> x - 40f
            else -> 2 * minOf(x, Panel.WIDTH - x)
        }
        val s = TextUtils.ellipsize(text, textPaint, room, TextUtils.TruncateAt.END)
        canvas.drawText(s, 0, s.length, x, y, textPaint)
    }

    /** Word-wrapped text; returns the baseline after the last line. */
    fun paragraph(
        text: String, x: Float, y: Float, size: Float, color: Int = TEXT,
        maxWidth: Float = Panel.WIDTH - x - 60f, maxLines: Int = 20, bold: Boolean = false,
    ): Float {
        var line = y
        var count = 0
        for (block in text.split('\n')) {
            var rest = block
            do {
                prepare(size, color, bold)
                textPaint.textAlign = Paint.Align.LEFT
                var n = textPaint.breakText(rest, true, maxWidth, null)
                if (n < rest.length && count < maxLines - 1) {
                    val space = rest.lastIndexOf(' ', n)
                    if (space > 0) n = space
                } else if (n < rest.length) {
                    n = rest.length // the last line gets ellipsised
                }
                text(rest.substring(0, n), x, line, size, color, maxWidth, bold)
                rest = rest.substring(n).trimStart()
                line += size * 1.35f
                if (++count >= maxLines) return line
            } while (rest.isNotEmpty())
        }
        return line
    }

    fun bitmap(b: Bitmap, x: Float, y: Float, w: Float, h: Float) {
        // Centre-crop.
        val scale = maxOf(w / b.width, h / b.height)
        val sw = (w / scale).toInt()
        val sh = (h / scale).toInt()
        val sx = (b.width - sw) / 2
        val sy = (b.height - sh) / 2
        r.set(x, y, x + w, y + h)
        canvas.drawBitmap(b, Rect(sx, sy, sx + sw, sy + sh), r, image)
    }

    /** Page title and a footer explaining the buttons. */
    fun frame(title: String, hints: String) {
        text(title, 56f, 84f, 48f, bold = true, maxWidth = 900f)
        text(hints, 56f, 690f, 27f, DIM)
    }

    private fun prepare(size: Float, color: Int, bold: Boolean) {
        textPaint.textSize = size
        textPaint.color = color
        textPaint.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    companion object {
        val BG = 0xFF0E1118.toInt()
        val CARD = 0xFF1C2130.toInt()
        val CARD_FOCUS = 0xFF33427E.toInt()
        val ACCENT = 0xFF8AA4FF.toInt()
        val TEXT = 0xFFF2F5FB.toInt()
        val DIM = 0xFFA6B0C4.toInt()
        val GOOD = 0xFF4ADE80.toInt()
        val BAD = 0xFFF87171.toInt()
        val SCRIM = 0xCC0B0D12.toInt()
    }
}
