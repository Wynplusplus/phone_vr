/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.emulator

import android.view.KeyEvent
import org.novavr.app.pad.Pad

/**
 * Controller buttons as LibretroDroid wants them: named after the Super
 * Nintendo pad, so A is the right and B the lower button.
 *
 * Android's names say where a button sits, whatever is printed on it. Only a
 * controller whose buttons the player had to set up in an unusual order is
 * read by its printed names.
 */
fun retroKey(keyCode: Int, pad: Pad?, learned: Map<Int, Pad>): Int? {
    val byPosition = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
        KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
        KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
        KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
        else -> null
    }
    if (byPosition != null && hasUsualFace(learned)) return byPosition
    return when (pad) {
        Pad.CONFIRM -> KeyEvent.KEYCODE_BUTTON_A
        Pad.BACK -> KeyEvent.KEYCODE_BUTTON_B
        Pad.SEARCH -> KeyEvent.KEYCODE_BUTTON_X
        Pad.RECENTER -> KeyEvent.KEYCODE_BUTTON_Y
        Pad.L -> KeyEvent.KEYCODE_BUTTON_L1
        Pad.R -> KeyEvent.KEYCODE_BUTTON_R1
        Pad.ZL -> KeyEvent.KEYCODE_BUTTON_L2
        Pad.ZR -> KeyEvent.KEYCODE_BUTTON_R2
        Pad.MENU -> KeyEvent.KEYCODE_BUTTON_START
        Pad.UP -> KeyEvent.KEYCODE_DPAD_UP
        Pad.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
        Pad.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
        Pad.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
        else -> keyCode.takeIf { it in PLAIN }
    }
}

private fun hasUsualFace(learned: Map<Int, Pad>): Boolean {
    val face = learned.filterValues { it in FACE }
    return face.isEmpty() || face == XBOX || face == NINTENDO
}

private val PLAIN = setOf(KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR)
private val FACE = setOf(Pad.CONFIRM, Pad.BACK, Pad.SEARCH, Pad.RECENTER)
private val XBOX = mapOf(
    KeyEvent.KEYCODE_BUTTON_A to Pad.CONFIRM, KeyEvent.KEYCODE_BUTTON_B to Pad.BACK,
    KeyEvent.KEYCODE_BUTTON_X to Pad.SEARCH, KeyEvent.KEYCODE_BUTTON_Y to Pad.RECENTER,
)
private val NINTENDO = mapOf(
    KeyEvent.KEYCODE_BUTTON_A to Pad.BACK, KeyEvent.KEYCODE_BUTTON_B to Pad.CONFIRM,
    KeyEvent.KEYCODE_BUTTON_X to Pad.RECENTER, KeyEvent.KEYCODE_BUTTON_Y to Pad.SEARCH,
)

/** Playing with a keyboard. */
fun retroKeyOfKeyboard(keyCode: Int): Int? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> keyCode
    KeyEvent.KEYCODE_X -> KeyEvent.KEYCODE_BUTTON_A
    KeyEvent.KEYCODE_Z, KeyEvent.KEYCODE_Y -> KeyEvent.KEYCODE_BUTTON_B // the same key on German keyboards
    KeyEvent.KEYCODE_S -> KeyEvent.KEYCODE_BUTTON_X
    KeyEvent.KEYCODE_A -> KeyEvent.KEYCODE_BUTTON_Y
    KeyEvent.KEYCODE_Q -> KeyEvent.KEYCODE_BUTTON_L1
    KeyEvent.KEYCODE_W -> KeyEvent.KEYCODE_BUTTON_R1
    KeyEvent.KEYCODE_ENTER -> KeyEvent.KEYCODE_BUTTON_START
    KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_SHIFT_RIGHT -> KeyEvent.KEYCODE_BUTTON_SELECT
    else -> null
}
