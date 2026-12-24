/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.input.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.novavr.app.input.MouseButtons
import org.novavr.app.input.PointerBackend
import org.novavr.app.settings.RightClickAction
import kotlin.math.hypot

/**
 * Mouse to touch for a game that keeps window focus. Android cancels an
 * injected gesture whenever the real mouse reports a button, drag or wheel
 * event, so presses are recorded and replayed just after the release.
 */
class ReplayPointerBackend(
    private val service: AccessibilityService,
    private val rightClick: () -> RightClickAction,
    private val bounds: () -> RectF,
) : PointerBackend {
    override val name = "Taps"
    override val nativeMouse = false

    private val handler = Handler(Looper.getMainLooper())
    private val wheel = AccessibilityPointerBackend(service, rightClick, bounds)
    private var path: Path? = null
    private var downAt = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var travelled = 0f
    private var wheelV = 0f
    private var wheelH = 0f

    private val flushWheel = Runnable {
        wheel.scroll(lastX, lastY, wheelV, wheelH)
        wheelV = 0f
        wheelH = 0f
    }

    override fun buttonDown(x: Float, y: Float, button: Int, buttonState: Int) {
        if (button != MouseButtons.PRIMARY) return
        place(x, y)
        path = Path().apply { moveTo(lastX, lastY) }
        travelled = 0f
        downAt = SystemClock.uptimeMillis()
    }

    override fun move(x: Float, y: Float, buttonState: Int) {
        val p = path ?: return
        val fromX = lastX
        val fromY = lastY
        place(x, y)
        travelled += hypot(lastX - fromX, lastY - fromY)
        p.lineTo(lastX, lastY)
    }

    override fun buttonUp(x: Float, y: Float, button: Int, buttonState: Int) {
        if (button == MouseButtons.SECONDARY) {
            when (rightClick()) {
                RightClickAction.BACK -> service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                RightClickAction.LONG_PRESS -> { place(x, y); replay(point(), LONG_PRESS_MS) }
            }
            return
        }
        val recorded = path ?: return
        if (button != MouseButtons.PRIMARY) return
        path = null
        val held = SystemClock.uptimeMillis() - downAt
        // A click with a trembling hand is still a click.
        replay(if (travelled < CLICK_SLOP_PX) point() else recorded, held.coerceIn(MIN_PRESS_MS, MAX_PRESS_MS))
    }

    override fun scroll(x: Float, y: Float, vertical: Float, horizontal: Float) {
        place(x, y)
        wheelV += vertical
        wheelH += horizontal
        handler.removeCallbacks(flushWheel)
        handler.postDelayed(flushWheel, SETTLE_MS)
    }

    override fun cancel() {
        path = null
        wheelV = 0f
        wheelH = 0f
        handler.removeCallbacksAndMessages(null)
        wheel.cancel()
    }

    private fun place(x: Float, y: Float) {
        val b = bounds()
        lastX = x.coerceIn(b.left, (b.right - 1f).coerceAtLeast(b.left))
        lastY = y.coerceIn(b.top, (b.bottom - 1f).coerceAtLeast(b.top))
    }

    private fun point() = Path().apply { moveTo(lastX, lastY) }

    private fun replay(path: Path, durationMs: Long) {
        handler.postDelayed({
            service.dispatchGesture(
                GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs)).build(),
                null, null,
            )
        }, SETTLE_MS)
    }

    private companion object {
        /** Lets the remaining events of a physical release pass first. */
        const val SETTLE_MS = 40L
        const val MIN_PRESS_MS = 60L
        const val MAX_PRESS_MS = 3_000L
        const val LONG_PRESS_MS = 700L
        const val CLICK_SLOP_PX = 12f
    }
}
