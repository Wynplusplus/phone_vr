/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.pad

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.core.content.edit
import kotlin.math.abs

/** Controller-independent actions. A / B mean the *printed* letters. */
enum class Pad(val label: String) {
    UP("Up"), DOWN("Down"), LEFT("Left"), RIGHT("Right"),
    CONFIRM("A"), BACK("B"), SEARCH("X"), RECENTER("Y"),
    L("L"), R("R"), ZL("ZL"), ZR("ZR"), MENU("+"), HOME("Home"),
}

/** Default key code meaning. Pure, so it can be unit tested. */
fun defaultPad(keyCode: Int, nintendoLayout: Boolean): Pad? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_UP -> Pad.UP
    KeyEvent.KEYCODE_DPAD_DOWN -> Pad.DOWN
    KeyEvent.KEYCODE_DPAD_LEFT -> Pad.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> Pad.RIGHT
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Pad.CONFIRM
    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> Pad.BACK
    // Android names buttons by Xbox position: bottom A, right B, left X, top Y.
    // Nintendo prints B, A, Y, X in those places.
    KeyEvent.KEYCODE_BUTTON_A -> if (nintendoLayout) Pad.BACK else Pad.CONFIRM
    KeyEvent.KEYCODE_BUTTON_B -> if (nintendoLayout) Pad.CONFIRM else Pad.BACK
    KeyEvent.KEYCODE_BUTTON_X -> if (nintendoLayout) Pad.RECENTER else Pad.SEARCH
    KeyEvent.KEYCODE_BUTTON_Y -> if (nintendoLayout) Pad.SEARCH else Pad.RECENTER
    KeyEvent.KEYCODE_BUTTON_L1 -> Pad.L
    KeyEvent.KEYCODE_BUTTON_R1 -> Pad.R
    KeyEvent.KEYCODE_BUTTON_L2 -> Pad.ZL
    KeyEvent.KEYCODE_BUTTON_R2 -> Pad.ZR
    KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU -> Pad.MENU
    KeyEvent.KEYCODE_BUTTON_MODE -> Pad.HOME
    else -> null
}

/** Menu shortcuts of a real keyboard, beyond arrows, Enter and Esc. */
fun keyboardPad(keyCode: Int): Pad? = when (keyCode) {
    KeyEvent.KEYCODE_SPACE -> Pad.CONFIRM
    KeyEvent.KEYCODE_DEL -> Pad.BACK
    KeyEvent.KEYCODE_SLASH, KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_X -> Pad.SEARCH
    KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_Y -> Pad.RECENTER
    KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> Pad.L
    KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> Pad.R
    KeyEvent.KEYCODE_PAGE_UP -> Pad.ZL
    KeyEvent.KEYCODE_PAGE_DOWN -> Pad.ZR
    else -> null
}

/** Nintendo vendor id, or a clone that announces itself as a Switch pad. */
fun isNintendoLayout(vendorId: Int, name: String): Boolean {
    val n = name.lowercase()
    return vendorId == 0x057e || "nintendo" in n || "switch" in n || n == "pro controller"
}

/** Per-controller button assignments learned in the setup screen, with automatic defaults. */
class PadMappings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("pad_mappings", Context.MODE_PRIVATE)
    private val cache = HashMap<String, Map<Int, Pad>>()

    fun map(event: KeyEvent): Pad? {
        val device = event.device
        // Newer Android versions turn a controller's Home button into the phone's Home key.
        if (event.keyCode == KeyEvent.KEYCODE_HOME) {
            return if (event.isFromSource(InputDevice.SOURCE_GAMEPAD)) Pad.HOME else null
        }
        val gamepadKey = KeyEvent.isGamepadButton(event.keyCode)
        if (device != null && gamepadKey) {
            val learned = learned(device)
            // A learned pad is authoritative for its buttons; only unknown ones fall back.
            if (learned.isNotEmpty()) {
                learned[event.keyCode]?.let { return it }
                val fallback = defaultPad(event.keyCode, false)
                return fallback.takeIf { it !in learned.values }
            }
        }
        val nintendo = device != null && isNintendoLayout(device.vendorId, device.name)
        return defaultPad(event.keyCode, nintendo)
    }

    fun hasLearned(device: InputDevice) = learned(device).isNotEmpty()

    fun save(device: InputDevice, mapping: Map<Int, Pad>) {
        prefs.edit { putString(key(device), encode(mapping)) }
        cache[key(device)] = mapping
    }

    fun clear(device: InputDevice) {
        prefs.edit { remove(key(device)) }
        cache.remove(key(device))
    }

    private fun learned(device: InputDevice) =
        cache.getOrPut(key(device)) { decode(prefs.getString(key(device), null)) }

    private fun key(d: InputDevice) = "${d.vendorId}:${d.productId}:${d.name}"

    companion object {
        fun encode(m: Map<Int, Pad>) = m.entries.joinToString(",") { "${it.key}=${it.value.name}" }
        fun decode(s: String?): Map<Int, Pad> = s.orEmpty().split(',').mapNotNull { part ->
            val (k, v) = part.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            val pad = Pad.entries.firstOrNull { it.name == v } ?: return@mapNotNull null
            (k.toIntOrNull() ?: return@mapNotNull null) to pad
        }.toMap()

        fun controllers(): List<InputDevice> = InputDevice.getDeviceIds().toList()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_GAMEPAD) }
            .distinctBy { it.descriptor }
    }
}

/** Turns stick / hat / trigger axes into [Pad] presses; the host repeats held directions. */
class PadAxes {
    /** Direction currently held, or null. */
    var held: Pad? = null
        private set
    private var zl = false
    private var zr = false

    /** Returns the presses that begin with this sample. */
    fun update(x: Float, y: Float, lt: Float, rt: Float): List<Pad> {
        val out = ArrayList<Pad>(2)
        val threshold = if (held == null) PRESS else RELEASE
        val direction = when {
            abs(x) < threshold && abs(y) < threshold -> null
            abs(x) > abs(y) -> if (x < 0) Pad.LEFT else Pad.RIGHT
            else -> if (y < 0) Pad.UP else Pad.DOWN
        }
        if (direction != held) {
            held = direction
            direction?.let(out::add)
        }
        val l = lt > if (zl) RELEASE else PRESS
        val r = rt > if (zr) RELEASE else PRESS
        if (l && !zl) out += Pad.ZL
        if (r && !zr) out += Pad.ZR
        zl = l; zr = r
        return out
    }

    fun update(e: MotionEvent): List<Pad> {
        fun strongest(vararg axes: Int) = axes.map { e.getAxisValue(it) }.maxByOrNull { abs(it) } ?: 0f
        // Pads that also send trigger *keys* would otherwise fire twice.
        val triggerKeys = e.device?.hasKeys(KeyEvent.KEYCODE_BUTTON_L2)?.firstOrNull() == true
        return update(
            strongest(MotionEvent.AXIS_X, MotionEvent.AXIS_HAT_X),
            strongest(MotionEvent.AXIS_Y, MotionEvent.AXIS_HAT_Y),
            if (triggerKeys) 0f else strongest(MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE),
            if (triggerKeys) 0f else strongest(MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS),
        )
    }

    fun reset() {
        held = null; zl = false; zr = false
    }

    private companion object {
        const val PRESS = 0.6f
        const val RELEASE = 0.4f
    }
}

enum class ChordAction { RECENTER, SMALLER, BIGGER, CLOSER, FARTHER, MENU, TYPE, POINTER }

/**
 * Shortcuts while a *game* has the controller. The modifier is Home, or both
 * stick buttons together. Modifier alone recentres; with a shoulder button it
 * resizes; with + it returns to the menu, with Y it types, with X it turns the
 * left stick into a pointer. Only these presses are withheld from
 * the game; a key-up is withheld exactly when its key-down was.
 */
class ChordDetector(private val onAction: (ChordAction) -> Unit) {
    private var home = false
    private var used = false
    private var left = false
    private var right = false
    private val consumed = HashSet<Int>()

    /** A modifier or a button of a shortcut is still down. */
    val holding get() = home || left && right || consumed.isNotEmpty()

    /** @return true if the event must not reach the game. */
    fun onKey(keyCode: Int, pad: Pad?, down: Boolean): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BUTTON_THUMBL || keyCode == KeyEvent.KEYCODE_BUTTON_THUMBR) {
            val both = left && right
            if (keyCode == KeyEvent.KEYCODE_BUTTON_THUMBL) left = down else right = down
            if (!both && left && right) onAction(ChordAction.RECENTER)
            return false
        }
        if (pad == Pad.HOME) {
            if (down && !home) {
                home = true; used = false
            } else if (!down && home) {
                home = false
                if (!used) onAction(ChordAction.RECENTER)
            }
            return true
        }
        if (!down) return consumed.remove(keyCode)
        if (keyCode in consumed) return true // auto-repeat
        if (!home && !(left && right)) return false
        val action = when (pad) {
            Pad.L -> ChordAction.SMALLER
            Pad.R -> ChordAction.BIGGER
            Pad.ZL -> ChordAction.CLOSER
            Pad.ZR -> ChordAction.FARTHER
            Pad.MENU -> ChordAction.MENU
            Pad.RECENTER -> ChordAction.TYPE
            Pad.SEARCH -> ChordAction.POINTER
            else -> return false
        }
        used = true
        consumed += keyCode
        onAction(action)
        return true
    }
}
