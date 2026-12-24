/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.input

import android.view.InputDevice
import android.view.MotionEvent

/**
 * Relative motion of a mouse, captured or not. An uncaptured pointer stops at
 * the display edges, but its relative axes keep reporting, so the virtual
 * cursor can move at the same speed everywhere.
 */
class MouseMotion {
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    var dx = 0f
        private set
    var dy = 0f
        private set

    fun update(event: MotionEvent) {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE_RELATIVE)) {
            dx = event.x
            dy = event.y
            for (i in 0 until event.historySize) {
                dx += event.getHistoricalX(i)
                dy += event.getHistoricalY(i)
            }
            if (event.actionMasked != MotionEvent.ACTION_MOVE) { dx = 0f; dy = 0f }
            return
        }
        dx = event.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
        dy = event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
        for (i in 0 until event.historySize) {
            dx += event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_X, i)
            dy += event.getHistoricalAxisValue(MotionEvent.AXIS_RELATIVE_Y, i)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_MOVE ->
                // Some touchpads only report positions.
                if (dx == 0f && dy == 0f && !lastX.isNaN()) {
                    dx = event.x - lastX
                    dy = event.y - lastY
                }
            // Button and enter/exit events repeat the last motion's axes.
            else -> { dx = 0f; dy = 0f }
        }
        lastX = event.x
        lastY = event.y
    }
}
