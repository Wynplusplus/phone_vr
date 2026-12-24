/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.cardboard

import android.os.Build

/**
 * True pixels per inch of the phone's screen. The lens model works in
 * millimetres, so a wrong value shrinks the picture and shows it double.
 * Some systems report a generic figure instead of the panel's.
 */
object ScreenDensity {
    /** Measured panels, by `Build.DEVICE`. */
    private val panels = mapOf(
        "FP5" to 459f, // Fairphone 5: 1224 x 2700 on 6.46"; the system says 320
    )

    fun correct(reported: Float, device: String = Build.DEVICE.orEmpty()): Float = panels[device] ?: reported

    /** The panel's real density, or 0 when the system's value has to do. */
    internal fun override(device: String = Build.DEVICE.orEmpty()): Float = panels[device] ?: 0f
}
