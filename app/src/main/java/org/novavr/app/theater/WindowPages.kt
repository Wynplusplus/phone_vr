/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import org.novavr.app.input.shizuku.ShizukuManager
import org.novavr.app.input.shizuku.ShizukuStatus
import org.novavr.app.pad.ChordAction
import org.novavr.app.pad.ChordDetector
import org.novavr.app.pad.Pad
import org.novavr.app.vr.WindowPlacement
import org.novavr.app.windows.AppWindow
import org.novavr.app.windows.AppWindows
import kotlin.math.abs

/**
 * Apps in floating windows, side by side around the user. The window the user
 * looks at gets the input: a pointer on the left stick, or the bare controller.
 */
class WindowsPage(host: TheaterHost, private val open: GameApp? = null) : ListPage(host) {
    private val main = Handler(Looper.getMainLooper())
    private val store = GameApps(host.activity)
    private var shown = false
    private var menu = false
    private var notice = ""
    private var active: AppWindow? = null
    private var turn = 0f // degrees by which L / R have turned the windows
    private var turnTarget = 0f
    private var chords = newChords()
    private var ticks = 0

    override val showsPanel get() = menu || AppWindows.list.isEmpty() || notice.isNotEmpty()
    override val wantsPointer get() = !showsPanel && active?.direct == false
    override val wantsGamepad get() = !showsPanel && active?.direct == true

    // Layout --------------------------------------------------------------------

    private fun scale(window: AppWindow) = if (window.portrait) 1.2f else if (AppWindows.list.size == 1) 1f else 0.8f

    /** Centre of every window, before turning; the first one is straight ahead. */
    private fun centres(): List<Float> {
        val out = ArrayList<Float>()
        var edge = 0f
        for (w in AppWindows.list) {
            val width = host.windowDegrees(w.width.toFloat() / w.height, scale(w))
            out += if (out.isEmpty()) 0f else edge + GAP + width / 2
            edge = out.last() + width / 2
        }
        return out
    }

    override val windows: List<WindowPlacement>
        get() {
            val centres = centres()
            return AppWindows.list.mapIndexed { i, w ->
                WindowPlacement(w.source, centres[i] - turn, scale(w), focused = w === active && !showsPanel)
            }
        }

    /** Follows the user's gaze and turns the windows. */
    private val follow = object : Runnable {
        override fun run() {
            if (!shown) return
            var changed = false
            if (turn != turnTarget) {
                val step = turnTarget - turn
                turn = if (abs(step) < 0.5f) turnTarget else turn + step * 0.25f
                changed = true
            } else if (!menu && !pressed) {
                val gaze = host.gazeDegrees + turn
                val centres = centres()
                val list = AppWindows.list
                val nearest = centres.indices.minByOrNull { abs(centres[it] - gaze) }
                val current = list.indexOf(active)
                // A little reluctance, so that it does not flicker between two windows.
                if (nearest != null && nearest != current &&
                    (current < 0 || abs(centres[nearest] - gaze) + 5f < abs(centres[current] - gaze))
                ) {
                    activate(list[nearest])
                    changed = true
                }
            }
            if (changed) host.invalidate()
            if (++ticks % CHECK_TICKS == 0) AppWindows.checkApps()
            main.postDelayed(this, if (turn != turnTarget) 16 else 100)
        }
    }

    private fun activate(window: AppWindow?) {
        release()
        active = window
        chords = newChords()
        selectDown = false
        startDown = false
    }

    private fun bringToFront(window: AppWindow) {
        activate(window)
        // Straight ahead of where the user looks now.
        turnTarget = centres().getOrElse(AppWindows.list.indexOf(window)) { 0f } - host.gazeDegrees
    }

    private fun next(direction: Int) {
        val list = AppWindows.list
        if (list.size > 1) bringToFront(list[(list.indexOf(active) + direction + list.size) % list.size])
    }

    override fun onShow() {
        shown = true
        AppWindows.onChange = {
            if (active !in AppWindows.list) {
                activate(null)
                AppWindows.list.lastOrNull()?.let(::bringToFront)
            }
            host.invalidate()
        }
        if (open != null && !asked) {
            asked = true
            notice = "Opening ${open.name}…"
            store.played(open.packageName)
            AppWindows.open(open.packageName, open.name, portrait = false, ::opened)
        } else if (active == null || active !in AppWindows.list) {
            AppWindows.list.firstOrNull()?.let(::activate)
        }
        main.post(follow)
        host.invalidate()
    }

    private var asked = false
    private fun opened(window: AppWindow?, problem: String?) {
        notice = problem.orEmpty()
        failed = problem != null
        if (window != null) bringToFront(window)
        host.invalidate()
    }

    private var failed = false

    override fun onHide() {
        shown = false
        release()
        AppWindows.onChange = {}
        main.removeCallbacks(follow)
    }

    // Menu ------------------------------------------------------------------------

    private enum class Item { RESUME, ADD, MODE, TYPE, SHAPE, CLOSE, CLOSE_ALL, LEAVE }

    override val size get() = if (AppWindows.list.isEmpty() || notice.isNotEmpty()) 0 else Item.entries.size

    override fun row(index: Int): Row {
        val name = active?.title.orEmpty()
        return when (Item.entries[index]) {
            Item.RESUME -> Row("Continue")
            Item.ADD -> Row("Open another app", "${AppWindows.list.size} of ${AppWindows.MAX} open")
            Item.MODE -> Row("Controller in $name", if (active?.direct == true) "Game controller" else "Pointer")
            Item.TYPE -> Row("Type in $name")
            Item.SHAPE -> Row("Shape of $name", if (active?.portrait == true) "Upright" else "Wide")
            Item.CLOSE -> Row("Close $name")
            Item.CLOSE_ALL -> Row("Close all windows")
            Item.LEAVE -> Row("ShineView menu", "Windows stay open")
        }
    }

    override fun choose(index: Int) {
        val window = active
        when (Item.entries[index]) {
            Item.RESUME -> menu = false
            Item.ADD -> { menu = false; host.pop() }
            Item.MODE -> { window?.let { it.direct = !it.direct }; menu = false }
            Item.TYPE -> { menu = false; type() }
            Item.SHAPE -> if (window != null) {
                menu = false
                notice = "Opening ${window.title}…"
                AppWindows.reopenInOtherShape(window, ::opened)
            }
            Item.CLOSE -> { menu = false; window?.let(AppWindows::close) }
            Item.CLOSE_ALL -> { menu = false; AppWindows.list.toList().forEach(AppWindows::close); host.pop() }
            Item.LEAVE -> { menu = false; host.pop() }
        }
        host.invalidate()
    }

    private fun openMenu() {
        release()
        // Their release goes to the menu, not to the window.
        selectDown = false
        startDown = false
        chords = newChords()
        focus = 0
        menu = true
        host.invalidate()
    }

    private fun type() {
        val window = active ?: return
        host.push(
            KeyboardPage(host, "Type in ${window.title}", maxLength = 300) { text ->
                AppWindows.send(window) { shell, id ->
                    if (!shell.typeText(id, text)) {
                        // Umlauts and the like: no key of Android's own keyboard makes them.
                        host.activity.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("ShineView", text))
                        press(KeyEvent.KEYCODE_PASTE)
                    }
                }
            },
        )
    }

    override fun draw(p: Painter) {
        p.background(if (AppWindows.list.isEmpty()) Painter.BG else 0xEE0E1118.toInt())
        when {
            notice.isNotEmpty() -> {
                p.frame("Apps", if (failed) "A  OK" else "")
                p.paragraph(notice, 56f, 190f, 40f)
            }
            AppWindows.list.isEmpty() -> {
                p.frame("Apps", "B  Back")
                p.paragraph("No window is open.", 56f, 190f, 40f)
            }
            else -> {
                p.frame("Windows", "A  Choose     B  Continue")
                drawRows(p)
            }
        }
    }

    // Input -----------------------------------------------------------------------

    override fun onPad(pad: Pad): Boolean {
        if (showsPanel) {
            if (notice.isNotEmpty()) {
                if (!failed) return pad != Pad.BACK
                notice = ""
                failed = false
                if (AppWindows.list.isEmpty()) host.pop()
                return true
            }
            if (menu && pad == Pad.BACK) { menu = false; return true }
            return super.onPad(pad)
        }
        if (active?.direct == true) { // only the phone's back gesture and taps
            if (pad == Pad.BACK || pad == Pad.CONFIRM) openMenu()
            return true
        }
        when (pad) {
            Pad.CONFIRM -> Unit // a touch, see onPadButton
            Pad.BACK -> press(KeyEvent.KEYCODE_BACK)
            Pad.UP -> scroll(1f)
            Pad.DOWN -> scroll(-1f)
            Pad.LEFT, Pad.L -> next(-1)
            Pad.RIGHT, Pad.R -> next(1)
            Pad.RECENTER -> type()
            Pad.SEARCH, Pad.MENU -> openMenu()
            Pad.ZL -> host.adjust(Pad.L)
            Pad.ZR -> host.adjust(Pad.R)
            else -> return false
        }
        return true
    }

    private var pressed = false
    private var downTime = 0L
    private var x = Panel.WIDTH / 2f
    private var y = Panel.HEIGHT / 2f

    private fun touch(action: Int) {
        val window = active ?: return
        AppWindows.send(window) { shell, id ->
            shell.touch(id, action, x / Panel.WIDTH * window.width, y / Panel.HEIGHT * window.height, downTime)
        }
    }

    private fun touching(down: Boolean) {
        if (down == pressed) return
        if (down) downTime = SystemClock.uptimeMillis()
        pressed = down
        touch(if (down) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_UP)
    }

    private fun release() = touching(false)

    override fun onStick(x: Float, y: Float) {
        this.x = x
        this.y = y
        if (pressed) touch(MotionEvent.ACTION_MOVE)
    }

    override fun onPadButton(pad: Pad, down: Boolean) {
        if (pad == Pad.CONFIRM && !showsPanel) touching(down)
    }

    private var rightDown = false
    override fun onPointer(x: Float, y: Float, buttons: Int) {
        onStick(x, y)
        touching(buttons and 1 != 0)
        val right = buttons and 4 != 0
        if (right && !rightDown) press(KeyEvent.KEYCODE_BACK)
        rightDown = right
    }

    override fun onWheel(direction: Int) {
        if (showsPanel) super.onWheel(direction) else scroll(direction.toFloat())
    }

    private fun scroll(amount: Float) {
        val window = active ?: return
        AppWindows.send(window) { shell, id ->
            shell.scroll(id, x / Panel.WIDTH * window.width, y / Panel.HEIGHT * window.height, amount)
        }
    }

    private fun press(keyCode: Int) {
        val window = active ?: return
        AppWindows.send(window) { shell, id ->
            shell.forwardKey(id, KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            shell.forwardKey(id, KeyEvent(KeyEvent.ACTION_UP, keyCode))
        }
    }

    override fun onRawKey(event: KeyEvent): Boolean {
        if (showsPanel || event.keyCode == KeyEvent.KEYCODE_HOME) return false
        if (event.isCtrlPressed && event.isAltPressed) {
            if (event.action == KeyEvent.ACTION_DOWN) when (event.keyCode) {
                KeyEvent.KEYCODE_M -> openMenu()
                KeyEvent.KEYCODE_DPAD_LEFT -> next(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> next(1)
                KeyEvent.KEYCODE_R -> host.adjust(Pad.RECENTER)
            }
            return true
        }
        active?.let { w -> AppWindows.send(w) { shell, id -> shell.forwardKey(id, event) } }
        return true
    }

    private fun newChords() = ChordDetector { action ->
        when (action) {
            ChordAction.RECENTER -> host.adjust(Pad.RECENTER)
            ChordAction.SMALLER -> next(-1)
            ChordAction.BIGGER -> next(1)
            ChordAction.CLOSER -> host.adjust(Pad.L)
            ChordAction.FARTHER -> host.adjust(Pad.R)
            ChordAction.MENU -> openMenu()
            ChordAction.TYPE -> type()
            ChordAction.POINTER -> { active?.direct = false; host.invalidate() }
        }
    }

    private var selectDown = false
    private var startDown = false

    override fun onGameKey(event: KeyEvent, pad: Pad?): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        if (pad == null && !KeyEvent.isGamepadButton(event.keyCode)) return onRawKey(event)
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_SELECT) selectDown = down
        if (event.keyCode == KeyEvent.KEYCODE_BUTTON_START) startDown = down
        if (chords.onKey(event.keyCode, pad, down)) return true
        if (selectDown && startDown) { openMenu(); return true }
        active?.let { w -> AppWindows.send(w) { shell, id -> shell.forwardKey(id, event) } }
        return true
    }

    override fun onGameMotion(event: MotionEvent) {
        active?.let { w -> AppWindows.send(w) { shell, id -> shell.forwardMotion(id, event) } }
    }

    private companion object {
        const val GAP = 5f
        const val CHECK_TICKS = 30
    }
}

/** Explains the one-time setup of floating windows. */
class WindowSetupPage(host: TheaterHost) : Page(host) {
    override fun onShow() = ShizukuManager.refresh()

    override fun draw(p: Painter) {
        p.background()
        val status = ShizukuManager.status.value
        p.frame("Floating windows", if (status.authorized) "B  Back" else "A  ${action(status)}     B  Back")
        val y = p.paragraph(
            if (status.authorized) "Floating windows are ready. Go back and press A on an app."
            else "Android only lets a helper app open other apps in windows of their own. This helper is Shizuku, a free app. " +
                "Take the phone out of the headset for this.",
            56f, 176f, 34f,
        )
        if (!status.authorized) p.paragraph(steps(status), 56f, y + 20f, 34f, bold = true)
    }

    private fun action(status: ShizukuStatus) = when (status) {
        ShizukuStatus.NotInstalled -> "Get Shizuku"
        ShizukuStatus.PermissionRequired, ShizukuStatus.PermissionDenied -> "Allow"
        else -> "Open Shizuku"
    }

    private fun steps(status: ShizukuStatus) = when (status) {
        ShizukuStatus.NotInstalled -> "Next: install Shizuku from its website."
        ShizukuStatus.PermissionRequired, ShizukuStatus.PermissionDenied -> "Next: allow ShineView to use Shizuku."
        else -> "Next: start Shizuku with “Wireless debugging” and follow its steps. This is needed again after every restart of the phone."
    }

    override fun onPad(pad: Pad): Boolean {
        if (pad != Pad.CONFIRM) return false
        val status = ShizukuManager.status.value
        if (!status.authorized) openShizuku(host.activity, status)
        return true
    }

    companion object {
        fun openShizuku(activity: android.app.Activity, status: ShizukuStatus) {
            when (status) {
                ShizukuStatus.PermissionRequired, ShizukuStatus.PermissionDenied -> ShizukuManager.requestPermission()
                ShizukuStatus.NotInstalled -> open(activity, Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                else -> activity.packageManager.getLaunchIntentForPackage(ShizukuManager.PACKAGE)?.let { open(activity, it) }
            }
        }

        private fun open(activity: android.app.Activity, intent: Intent) {
            runCatching { activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}
