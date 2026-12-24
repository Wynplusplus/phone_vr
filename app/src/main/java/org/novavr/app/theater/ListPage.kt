/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.graphics.Bitmap
import android.graphics.Paint
import org.novavr.app.pad.Pad

/** A scrolling list, one line per entry. */
abstract class ListPage(host: TheaterHost) : Page(host) {
    class Row(val title: String, val note: String = "", val image: Bitmap? = null)

    protected var focus = 0
    private var first = 0

    protected abstract val size: Int
    protected abstract fun row(index: Int): Row
    protected abstract fun choose(index: Int)

    /** Shows the rows below the page title. */
    protected fun drawRows(p: Painter) {
        if (size == 0) return
        focus = focus.coerceIn(0, size - 1)
        first = first.coerceIn((focus - ROWS + 1).coerceAtLeast(0), focus)
        for (i in first until minOf(first + ROWS, size)) {
            val row = row(i)
            val y = 112f + (i - first) * 76f
            if (i == focus) p.box(44f, y, 1192f, 72f, Painter.CARD_FOCUS, 14f)
            p.target(44f, y, 1192f, 76f, hover = { focus = i }) { focus = i; choose(i) }
            row.image?.let { p.bitmap(it, 56f, y + 4f, 114f, 64f) }
            val left = if (row.image == null) 68f else 190f
            p.text(row.title, left, y + 48f, 34f, maxWidth = 880f - left, bold = i == focus)
            p.text(row.note, 1212f, y + 47f, 27f, Painter.DIM, maxWidth = 310f, align = Paint.Align.RIGHT)
        }
        if (size > ROWS) {
            val track = ROWS * 76f - 4f
            p.box(1246f, 112f + track * first / size, 8f, track * ROWS / size, Painter.ACCENT, 4f)
        }
    }

    protected val visibleRows get() = first until minOf(first + ROWS, size)

    override fun onPad(pad: Pad): Boolean {
        when (pad) {
            Pad.UP -> if (focus > 0) focus--
            Pad.DOWN -> if (focus < size - 1) focus++
            Pad.LEFT -> focus = (focus - ROWS).coerceAtLeast(0)
            Pad.RIGHT -> focus = (focus + ROWS).coerceIn(0, (size - 1).coerceAtLeast(0))
            Pad.CONFIRM -> if (focus < size) choose(focus)
            else -> return false
        }
        return true
    }

    protected companion object {
        const val ROWS = 7
    }
}
