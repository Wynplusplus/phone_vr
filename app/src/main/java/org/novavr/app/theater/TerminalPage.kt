/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.widget.Toast
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TextStyle
import com.termux.terminal.WcWidth
import org.novavr.app.input.accessibility.VrLauncher
import org.novavr.app.mirror.ScreenMirrorService
import org.novavr.app.pad.Pad
import org.novavr.app.terminal.TermuxShell

/** Termux's command line inside ShineView. */
class TerminalPage(host: TheaterHost) : Page(host) {
    private val main = Handler(Looper.getMainLooper())
    private var scroll = 0
    private var redrawPending = false
    private val redraw = Runnable { redrawPending = false; host.invalidate() }

    private val terminal get() = TermuxShell.terminal
    private val installed get() = host.activity.packageManager.getLaunchIntentForPackage(GameApps.TERMUX) != null
    private val auto get() = VrLauncher.canType && VrLauncher.current != null

    override fun onShow() {
        TermuxShell.onChange = {
            // Fast output would otherwise draw hundreds of times a second.
            if (!redrawPending) { redrawPending = true; main.postDelayed(redraw, 33) }
        }
        TermuxShell.listen(host.activity.applicationContext)
        host.invalidate()
    }

    override fun onHide() {
        TermuxShell.onChange = {}
        main.removeCallbacks(redraw)
        redrawPending = false
    }

    override fun draw(p: Painter) {
        val t = terminal
        if (t != null) return drawTerminal(p, t)
        p.background()
        if (!installed) {
            p.frame("Terminal", "B  Back")
            p.paragraph("The command line comes from the Termux app, which is not installed. Get it from F-Droid, or install ShineView's full version, which includes it.", 56f, 190f, 38f)
            return
        }
        p.frame("Terminal", if (auto) "A  Connect     B  Back" else "A  Copy the command and open Termux     B  Back")
        val y = p.paragraph(
            if (auto) "Press A to connect to Termux. This page then shows its command line. The first time, Termux may ask something: answer with the arrows and A."
            else "Take the phone out of the headset and press A: Termux opens. Hold a finger on its screen, tap Paste and press Enter. Then come back here.",
            56f, 190f, 38f,
        )
        p.paragraph(
            "Then:  Y = type,  A = Enter,  arrows = earlier commands,  X = Ctrl+C,  L = Tab,  ZL / ZR = scroll,  B = menu (the shell keeps running).",
            56f, y + 30f, 32f, Painter.DIM,
        )
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textSize = 100f
        textSize = 100f * CELL_W / measureText("X")
    }

    private fun drawTerminal(p: Painter, t: TerminalEmulator) {
        val palette = t.mColors.mCurrentColors
        val reverse = t.isReverseVideo
        fun color(c: Int, bold: Boolean) = when {
            c and 0xFF000000.toInt() == 0xFF000000.toInt() -> c
            bold && c < 8 -> palette[c + 8]
            else -> palette[c]
        }
        p.background(palette[if (reverse) TextStyle.COLOR_INDEX_FOREGROUND else TextStyle.COLOR_INDEX_BACKGROUND])
        val screen = t.screen
        scroll = scroll.coerceIn(0, screen.activeTranscriptRows)
        val baseline = -paint.fontMetrics.ascent + (CELL_H - paint.fontMetrics.run { descent - ascent }) / 2
        for (row in 0 until t.mRows) {
            val line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(row - scroll))
            val y = TOP + row * CELL_H
            var at = 0
            var column = 0
            while (column < t.mColumns && at < line.spaceUsed) {
                val point = Character.codePointAt(line.mText, at, line.spaceUsed)
                var length = Character.charCount(point)
                val width = WcWidth.width(point).coerceAtLeast(1)
                // Accents follow their letter without a column of their own.
                while (at + length < line.spaceUsed) {
                    val next = Character.codePointAt(line.mText, at + length, line.spaceUsed)
                    if (WcWidth.width(next) > 0) break
                    length += Character.charCount(next)
                }
                val style = line.getStyle(column)
                val effect = TextStyle.decodeEffect(style)
                val bold = effect and TextStyle.CHARACTER_ATTRIBUTE_BOLD != 0
                var fg = color(TextStyle.decodeForeColor(style), bold)
                var bg = color(TextStyle.decodeBackColor(style), false)
                val cursor = scroll == 0 && row == t.cursorRow && column == t.cursorCol && t.isCursorEnabled
                if ((effect and TextStyle.CHARACTER_ATTRIBUTE_INVERSE != 0) != (reverse != cursor)) { val x = fg; fg = bg; bg = x }
                val x = LEFT + column * CELL_W
                if (bg != palette[TextStyle.COLOR_INDEX_BACKGROUND]) p.box(x, y, CELL_W * width + 0.5f, CELL_H + 0.5f, bg, 0f)
                if (point != ' '.code && effect and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE == 0) {
                    paint.color = fg
                    paint.isFakeBoldText = bold
                    paint.isUnderlineText = effect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE != 0
                    p.canvas.drawText(line.mText, at, length, x, y + baseline, paint)
                }
                at += length
                column += width
            }
        }
        p.box(0f, 672f, 1280f, 48f, Painter.CARD, 0f)
        p.text("Y  Type    A  Enter    X  Ctrl+C    L  Tab    ZL / ZR  Scroll    B  Menu", 640f, 706f, 27f, Painter.DIM, align = Paint.Align.CENTER)
    }

    private fun code(keyCode: Int, modifiers: Int = 0): String? {
        val t = terminal ?: return null
        return KeyHandler.getCode(keyCode, modifiers, t.isCursorKeysApplicationMode, t.isKeypadApplicationMode)
    }

    private fun send(text: String?) {
        if (text == null) return
        scroll = 0
        TermuxShell.send(text)
    }

    private fun connect() {
        if (!installed) return
        val command = TermuxShell.command(host.activity)
        val launcher = VrLauncher.current
        if (launcher != null && VrLauncher.canType) {
            launcher.runIn(GameApps.TERMUX, command, "Connecting to Termux…") {
                // Shows what Termux asks, then comes back here.
                val app = host.activity.applicationContext
                host.startGame(GameApps.TERMUX, command) {
                    app.startService(ScreenMirrorService.stopIntent(app))
                    app.startActivity(TheaterActivity.terminalIntent(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            return
        }
        host.activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(TermuxShell.clip(host.activity))
        Toast.makeText(host.activity, "Hold a finger on the screen, tap Paste, press Enter", Toast.LENGTH_LONG).show()
        host.activity.startActivity(host.activity.packageManager.getLaunchIntentForPackage(GameApps.TERMUX))
    }

    override fun onPad(pad: Pad): Boolean {
        if (terminal == null) {
            if (pad != Pad.CONFIRM) return false
            connect()
            return true
        }
        when (pad) {
            Pad.UP -> send(code(KeyEvent.KEYCODE_DPAD_UP))
            Pad.DOWN -> send(code(KeyEvent.KEYCODE_DPAD_DOWN))
            Pad.LEFT -> send(code(KeyEvent.KEYCODE_DPAD_LEFT))
            Pad.RIGHT -> send(code(KeyEvent.KEYCODE_DPAD_RIGHT))
            Pad.CONFIRM, Pad.MENU -> send("\r")
            Pad.SEARCH -> send("\u0003")
            Pad.L -> send("\t")
            Pad.ZL -> scroll += TermuxShell.ROWS / 2
            Pad.ZR -> scroll = (scroll - TermuxShell.ROWS / 2).coerceAtLeast(0)
            Pad.RECENTER -> host.push(
                KeyboardPage(host, "Command", maxLength = 300, terminal = true) { send(if (it == "\u0003") it else it + "\r") },
            )
            else -> return false
        }
        return true
    }

    override fun onClick() = Unit

    override fun onWheel(direction: Int) {
        scroll = (scroll + direction * 3).coerceAtLeast(0)
    }

    override fun onRawKey(event: KeyEvent): Boolean {
        if (terminal == null) return false
        val ctrl = event.isCtrlPressed
        // Right Alt types @, | and the like on many keyboards.
        val alt = event.metaState and KeyEvent.META_ALT_LEFT_ON != 0
        if (event.action != KeyEvent.ACTION_DOWN) return true
        if (ctrl && alt && event.keyCode == KeyEvent.KEYCODE_M) { host.pop(); return true }
        var modifiers = 0
        if (ctrl) modifiers = modifiers or KeyHandler.KEYMOD_CTRL
        if (alt) modifiers = modifiers or KeyHandler.KEYMOD_ALT
        if (event.isShiftPressed) modifiers = modifiers or KeyHandler.KEYMOD_SHIFT
        code(event.keyCode, modifiers)?.let { send(it); return true }
        val point = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON).inv())
        if (point <= 0) return true
        val typed = if (ctrl) controlCode(point) ?: return true else String(Character.toChars(point))
        send(if (alt) "\u001b$typed" else typed)
        return true
    }

    companion object {
        private const val CELL_W = 15.5f
        private const val CELL_H = 27.5f
        private const val LEFT = 20f
        private const val TOP = 8f

        /** Ctrl+C is 3, and so on; null if there is no such code. */
        fun controlCode(point: Int): String? = when (val c = point.toChar().uppercaseChar()) {
            ' ' -> "\u0000"
            in '@'..'_' -> (c.code - 64).toChar().toString()
            else -> null
        }
    }
}
