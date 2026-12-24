/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.swordfish.libretrodroid.session.LibretroDroidSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.novavr.app.emulator.EmulatorSession
import org.novavr.app.emulator.GameLibrary
import org.novavr.app.emulator.GameSystem
import org.novavr.app.emulator.Rom
import org.novavr.app.emulator.retroKey
import org.novavr.app.emulator.retroKeyOfKeyboard
import org.novavr.app.pad.ChordAction
import org.novavr.app.pad.ChordDetector
import org.novavr.app.pad.Pad
import org.novavr.app.pad.PadMappings
import kotlin.math.abs

/** The games in the player's folder, for the built-in emulator. */
class LibraryPage(host: TheaterHost) : ListPage(host) {
    private val library = GameLibrary(host.activity)
    private var all: List<Rom>? = null
    /** null = every console. */
    private var filter: GameSystem? = null

    private val shown get() = all.orEmpty().filter { filter == null || it.system == filter }
    override val size get() = shown.size

    override fun row(index: Int) = shown[index].let { Row(it.title, it.system?.label ?: "Zip file") }

    override fun choose(index: Int) = host.push(EmulatorPage(host, library, shown[index]))

    override fun onShow() {
        host.scope.launch {
            all = withContext(Dispatchers.IO) { library.scan() }
            host.invalidate()
        }
    }

    override fun draw(p: Painter) {
        p.background()
        val chosen = library.folder != null
        p.frame(
            "Console games" + (filter?.let { ": ${it.label}" } ?: ""),
            if (chosen) "A  Play     L / R  Console     X  Other folder     B  Back" else "A  Choose folder     B  Back",
        )
        val games = all
        when {
            !chosen -> p.paragraph(
                "Put your game files into one folder on the phone. Then take the phone out of the headset, press A and choose that folder.\n \n" +
                    "Works with: " + GameSystem.entries.joinToString(", ") { it.label } + ".",
                56f, 190f, 38f,
            )
            games == null -> p.text("Looking for games…", 56f, 190f, 38f, Painter.DIM)
            games.isEmpty() -> p.paragraph(
                "There are no games in this folder. PlayStation discs need a .cue, .chd or .pbp file. Press X to choose another folder.",
                56f, 190f, 38f,
            )
            else -> drawRows(p)
        }
    }

    override fun onPad(pad: Pad): Boolean {
        when (pad) {
            Pad.CONFIRM -> if (library.folder == null) host.chooseGameFolder() else return super.onPad(pad)
            Pad.SEARCH -> host.chooseGameFolder()
            Pad.L, Pad.R -> {
                val choices = listOf(null) + GameSystem.entries.filter { s -> all.orEmpty().any { it.system == s } }
                val step = if (pad == Pad.R) 1 else choices.size - 1
                filter = choices[(choices.indexOf(filter).coerceAtLeast(0) + step) % choices.size]
                focus = 0
            }
            else -> return super.onPad(pad)
        }
        return true
    }
}

/** A game in the built-in emulator, and its pause menu. */
class EmulatorPage(host: TheaterHost, private val library: GameLibrary, private val rom: Rom) : ListPage(host) {
    private val mappings = PadMappings(host.activity)
    private val saves = library.saves(rom)
    private var session: EmulatorSession? = null
    private var system: GameSystem? = null
    private var playing = false
    private var fast = false
    private var problem: String? = null
    private var notice = ""
    private var selectDown = false
    private var startDown = false
    private var chords = newChords()
    private val preparing: Job

    override val showsContent = true
    override val showsPanel get() = !playing
    override val wantsGamepad get() = playing

    init {
        preparing = host.scope.launch {
            try {
                val game = withContext(Dispatchers.IO) { library.prepare(rom) }
                library.played(rom)
                system = game.system
                host.content.setBufferSize(WIDTH, HEIGHT)
                session = EmulatorSession(
                    host.activity.applicationContext, game, saves, host.content.surface, WIDTH, HEIGHT,
                    onStarted = { play() }, onFailed = ::fail,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: "The game file cannot be read.")
            }
        }
    }

    private fun fail(message: String) {
        playing = false
        problem = message
        host.invalidate()
    }

    private fun play() {
        if (problem != null || !shown) return
        playing = true
        notice = ""
        chords = newChords()
        selectDown = false
        startDown = false
        session?.resume()
        host.invalidate()
    }

    private fun openMenu() {
        if (!playing) return
        playing = false
        focus = 0
        session?.pause()
        host.invalidate()
    }

    private var shown = false
    override fun onShow() { shown = true }
    override fun onHide() { shown = false; openMenu() }

    override fun onClose() {
        preparing.cancel()
        session?.close()
        session = null
    }

    // Pause menu ---------------------------------------------------------------

    private enum class Item { RESUME, SAVE, LOAD, SPEED, RESTART, LEAVE }

    override val size get() = if (problem == null && system != null) Item.entries.size else 0

    override fun row(index: Int) = when (Item.entries[index]) {
        Item.RESUME -> Row("Continue")
        Item.SAVE -> Row("Save this moment")
        Item.LOAD -> Row("Return to the saved moment", if (saves.hasState) "" else "Nothing saved yet")
        Item.SPEED -> Row("Speed", if (fast) "Double" else "Normal")
        Item.RESTART -> Row("Restart the game")
        Item.LEAVE -> Row("Leave the game")
    }

    override fun choose(index: Int) {
        val s = session ?: return
        when (Item.entries[index]) {
            Item.RESUME -> play()
            Item.SAVE -> s.saveState { ok -> say(if (ok) "Saved" else "This game could not be saved here") }
            Item.LOAD -> if (saves.hasState) s.loadState { ok -> if (ok) play() else say("The saved moment could not be loaded") }
            Item.SPEED -> { fast = !fast; s.speed(if (fast) 2 else 1) }
            Item.RESTART -> { s.restart(); play() }
            Item.LEAVE -> host.pop()
        }
    }

    private fun say(text: String) {
        notice = text
        host.invalidate()
    }

    override fun draw(p: Painter) {
        p.background(if (system == null || problem != null) Painter.BG else 0xE60E1118.toInt())
        p.frame(rom.title, if (size > 0) "A  Choose     B  Continue the game" else "B  Back")
        when {
            problem != null -> p.paragraph(checkNotNull(problem), 56f, 190f, 40f)
            size == 0 -> p.text("Loading…", 56f, 190f, 40f, Painter.DIM)
            else -> {
                drawRows(p)
                p.text(notice, 1224f, 640f, 32f, Painter.GOOD, align = android.graphics.Paint.Align.RIGHT)
                p.text("In the game, − and + together open this menu.", 56f, 640f, 28f, Painter.DIM, maxWidth = 800f)
            }
        }
    }

    override fun onPad(pad: Pad): Boolean {
        // Only the phone's back gesture and a tap get here during a game.
        if (playing) {
            if (pad == Pad.BACK || pad == Pad.CONFIRM) openMenu()
            return true
        }
        if (pad == Pad.BACK && size > 0) { play(); return true }
        return super.onPad(pad)
    }

    // Playing ------------------------------------------------------------------

    private fun newChords() = ChordDetector { action ->
        when (action) {
            ChordAction.RECENTER -> host.adjust(Pad.RECENTER)
            ChordAction.SMALLER -> host.adjust(Pad.L)
            ChordAction.BIGGER -> host.adjust(Pad.R)
            ChordAction.CLOSER -> host.adjust(Pad.ZL)
            ChordAction.FARTHER -> host.adjust(Pad.ZR)
            ChordAction.MENU -> openMenu()
            ChordAction.TYPE, ChordAction.POINTER -> Unit
        }
    }

    override fun onGameKey(event: KeyEvent, pad: Pad?): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (event.repeatCount > 0) return true
        val device = event.device
        val fromPad = pad == Pad.HOME || KeyEvent.isGamepadButton(event.keyCode) || device?.supportsSource(InputDevice.SOURCE_GAMEPAD) == true
        if (!fromPad) {
            if (event.keyCode == KeyEvent.KEYCODE_ESCAPE) { if (down) openMenu(); return true }
            val key = retroKeyOfKeyboard(event.keyCode) ?: return false
            session?.key(event.action, key)
            return true
        }
        if (chords.onKey(event.keyCode, pad, down)) return true
        if (!playing) return true // that was the menu shortcut
        val key = retroKey(event.keyCode, pad, device?.let(mappings::learned).orEmpty()) ?: return KeyEvent.isGamepadButton(event.keyCode)
        if (key == KeyEvent.KEYCODE_BUTTON_SELECT) selectDown = down
        if (key == KeyEvent.KEYCODE_BUTTON_START) startDown = down
        if (selectDown && startDown) openMenu() else session?.key(event.action, key)
        return true
    }

    private var leftTrigger = false
    private var rightTrigger = false

    override fun onGameMotion(event: MotionEvent) {
        val s = session ?: return
        fun axis(a: Int) = event.getAxisValue(a)
        val x = axis(MotionEvent.AXIS_X)
        val y = axis(MotionEvent.AXIS_Y)
        var hatX = axis(MotionEvent.AXIS_HAT_X)
        var hatY = axis(MotionEvent.AXIS_HAT_Y)
        if (system?.analog == true) {
            s.motion(LibretroDroidSession.MOTION_SOURCE_ANALOG_LEFT, x, y)
        } else {
            if (hatX == 0f && abs(x) > STICK_AS_DPAD) hatX = if (x > 0) 1f else -1f
            if (hatY == 0f && abs(y) > STICK_AS_DPAD) hatY = if (y > 0) 1f else -1f
        }
        s.motion(LibretroDroidSession.MOTION_SOURCE_DPAD, hatX, hatY)
        s.motion(LibretroDroidSession.MOTION_SOURCE_ANALOG_RIGHT, axis(MotionEvent.AXIS_Z), axis(MotionEvent.AXIS_RZ))
        // Pads that also send trigger keys are handled there.
        if (event.device?.hasKeys(KeyEvent.KEYCODE_BUTTON_L2)?.firstOrNull() == true) return
        val left = maxOf(axis(MotionEvent.AXIS_LTRIGGER), axis(MotionEvent.AXIS_BRAKE)) > 0.5f
        val right = maxOf(axis(MotionEvent.AXIS_RTRIGGER), axis(MotionEvent.AXIS_GAS)) > 0.5f
        if (left != leftTrigger) { leftTrigger = left; trigger(KeyEvent.KEYCODE_BUTTON_L2, Pad.ZL, left) }
        if (right != rightTrigger) { rightTrigger = right; trigger(KeyEvent.KEYCODE_BUTTON_R2, Pad.ZR, right) }
    }

    private fun trigger(keyCode: Int, pad: Pad, down: Boolean) {
        if (chords.onKey(keyCode, pad, down)) return
        session?.key(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode)
    }

    private companion object {
        const val WIDTH = 1920
        const val HEIGHT = 1080
        const val STICK_AS_DPAD = 0.5f
    }
}
