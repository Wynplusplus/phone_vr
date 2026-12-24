/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.PersistableBundle
import android.util.Base64
import android.view.KeyEvent
import androidx.core.content.edit
import org.novavr.app.fedora.VncClient
import org.novavr.app.input.accessibility.VrLauncher
import org.novavr.app.pad.Pad
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.zip.GZIPOutputStream

/**
 * Fedora with KDE, running on this phone in Termux. Android does not let one
 * app start commands in another, so the player starts it there; this page
 * connects by itself as soon as the desktop is up.
 */
class FedoraPage(host: TheaterHost) : Page(host) {
    private val prefs = host.activity.getSharedPreferences("fedora", Context.MODE_PRIVATE)
    private var client: VncClient? = null
    private var screen: Bitmap? = null
    private var reason: VncClient.Reason? = null
    private var startedAt = 0L
    private var x = Panel.WIDTH / 2f
    private var y = Panel.HEIGHT / 2f
    private var buttons = 0
    private val heldKeys = HashMap<Int, Int>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val retry = Runnable { connect() }

    private val password: String
        get() = prefs.getString("password", null) ?: buildString {
            val random = SecureRandom()
            repeat(8) { append(LETTERS[random.nextInt(LETTERS.length)]) }
        }.also { prefs.edit { putString("password", it) } }

    /** The setup ran at least once, or the desktop was seen. */
    private val setUpBefore get() = prefs.getBoolean("installed", false) || prefs.getBoolean("setup_started", false)

    override val wantsPointer get() = screen != null

    override fun onShow() = connect()

    override fun onHide() {
        main.removeCallbacks(retry)
        releaseAll()
        client?.close()
        client = null
        screen = null
    }

    private fun connect() {
        lateinit var mine: VncClient
        mine = VncClient(PORT, password, object : VncClient.Listener {
            override fun onFrame(bitmap: Bitmap) = main.post0 {
                if (client !== mine) return@post0
                screen = bitmap
                sendPendingText()
                prefs.edit { putBoolean("installed", true) }
                host.invalidate()
            }

            override fun onClosed(reason: VncClient.Reason) = main.post0 {
                if (client !== mine) return@post0
                client = null
                screen = null
                this@FedoraPage.reason = reason
                host.invalidate()
                // Repeating a wrong password would only get us locked out.
                if (reason != VncClient.Reason.WRONG_PASSWORD) main.postDelayed(retry, RETRY_MS)
            }
        })
        client = mine
        mine.start()
    }

    private inline fun android.os.Handler.post0(crossinline action: () -> Unit) {
        post { action() }
    }

    override fun draw(p: Painter) {
        p.background()
        screen?.let {
            synchronized(it) { p.bitmap(it, 0f, 0f, Panel.WIDTH.toFloat(), Panel.HEIGHT.toFloat()) }
            return
        }
        val installed = prefs.getBoolean("installed", false)
        val auto = VrLauncher.canType && VrLauncher.current != null
        if (auto && reason != VncClient.Reason.WRONG_PASSWORD) return drawAuto(p, setUpBefore)
        p.frame("Fedora", if (installed || reason == VncClient.Reason.WRONG_PASSWORD) "A  Open Termux     X  Set up again     B  Back" else "A  Copy the command and open Termux     B  Back")
        if (reason == VncClient.Reason.WRONG_PASSWORD) {
            p.paragraph("Fedora was set up with another password. Stop it in Termux with Ctrl+C, then press X here, paste the setup command there and start fedora again.", 56f, 170f, 36f)
            return
        }
        var y = p.paragraph(
            if (installed) "Fedora is not running. Take the phone out of the headset:" else "Fedora with KDE runs in the Termux app. Once, on the phone:",
            56f, 164f, 34f,
        ) + 14f
        val steps = if (installed) {
            listOf("1.  Press A: Termux opens.", "2.  Type  fedora  and press Enter.", "3.  Come back here. The desktop appears by itself.")
        } else {
            listOf(
                "1.  Press A: the setup command is copied and Termux opens.",
                "2.  Hold a finger on the Termux screen, tap Paste, press Enter.",
                "3.  After “Done”, type  fedora  and press Enter.",
                "4.  Come back here. The desktop appears by itself.",
            )
        }
        steps.forEach { y = p.paragraph(it, 56f, y, 35f, bold = true, maxLines = 2) + 6f }
        p.paragraph(
            "In Fedora: left stick or mouse = pointer, A = click, X = right-click, Y = type, + = Enter, up / down = scroll, B = this menu " +
                "(with a keyboard: Ctrl+Alt+M). " +
                if (installed) "" else "Setup downloads about 1.5 GB and needs 6 GB of storage.",
            56f, y + 18f, 27f, Painter.DIM,
        )
    }

    /** ShineView works Termux itself; the phone stays in the headset. */
    private fun drawAuto(p: Painter, installed: Boolean) {
        val starting = installed && android.os.SystemClock.uptimeMillis() - startedAt < START_MS && startedAt != 0L
        p.frame(
            "Fedora",
            if (installed) "A  Start     Y  Look at Termux     X  Set up again     B  Back" else "A  Install     B  Back",
        )
        val y = p.paragraph(
            when {
                starting -> "Fedora is starting. The desktop appears here by itself, usually within a minute."
                installed -> "Fedora is not running. Press A to start it."
                else -> "Fedora with KDE runs in the Termux app on this phone. Press A to install it."
            },
            56f, 176f, 40f, bold = true,
        ) + 20f
        p.paragraph(
            when {
                starting -> "If nothing happens, press Y to see what Termux says."
                installed -> "Left stick or mouse = pointer, A = click, X = right-click, Y = type, + = Enter, up / down = scroll, " +
                    "B = this menu (with a keyboard: Ctrl+Alt+M)."
                else -> "It downloads about 1.5 GB and needs 6 GB of storage. You can watch the progress in Termux; keep it open and " +
                    "the phone charging until it says “Done”. If Termux asks a question first, answer it with the arrows and A. Then press Home and +, and start Fedora here."
            },
            56f, y, 30f, Painter.DIM,
        )
    }

    /** @return false if the player has to do it by hand. */
    private fun automatic(pad: Pad): Boolean {
        val launcher = VrLauncher.current?.takeIf { VrLauncher.canType } ?: return false
        if (host.activity.packageManager.getLaunchIntentForPackage(TERMUX) == null) return false
        when {
            pad == Pad.RECENTER -> host.startGame(TERMUX)
            pad == Pad.SEARCH || !setUpBefore ->
                host.startGame(TERMUX, setupCommand()) { prefs.edit { putBoolean("setup_started", true) } }
            else -> {
                startedAt = android.os.SystemClock.uptimeMillis()
                launcher.runIn(TERMUX, "fedora", "Starting Fedora…") {
                    startedAt = 0L
                    host.startGame(TERMUX, "fedora") // shows what Termux asks
                }
            }
        }
        return true
    }

    override fun onPad(pad: Pad): Boolean {
        if (screen == null && pad in listOf(Pad.CONFIRM, Pad.SEARCH, Pad.RECENTER) && automatic(pad)) return true
        if (screen == null) {
            when (pad) {
                Pad.CONFIRM -> openTermux(setUp = !prefs.getBoolean("installed", false))
                Pad.SEARCH -> openTermux(setUp = true)
                else -> return false
            }
            return true
        }
        when (pad) {
            Pad.UP -> wheel(1)
            Pad.DOWN -> wheel(-1)
            Pad.LEFT -> press(0xFF51)
            Pad.RIGHT -> press(0xFF53)
            Pad.RECENTER -> host.push(KeyboardPage(host, "Type in Fedora", onDone = { pendingText = it }))
            Pad.MENU -> press(0xFF0D)
            Pad.CONFIRM, Pad.SEARCH -> Unit // as buttons, with their release: onPadButton
            else -> return false
        }
        return true
    }

    private var pendingText: String? = null

    /** Text from the on-screen keyboard, sent once connected again. */
    private fun sendPendingText() {
        val text = pendingText ?: return
        pendingText = null
        text.codePoints().forEach { c -> VncClient.keysym(0, c)?.let(::press) }
    }

    override fun onPadButton(pad: Pad, down: Boolean) {
        val bit = when (pad) { Pad.CONFIRM -> LEFT; Pad.SEARCH -> RIGHT; else -> return }
        onPointer(x, y, if (down) buttons or bit else buttons and bit.inv())
    }

    override fun onPointer(x: Float, y: Float, buttons: Int) {
        this.x = x
        this.y = y
        this.buttons = buttons
        val s = screen ?: return
        client?.pointer(
            (x * s.width / Panel.WIDTH).toInt().coerceIn(0, s.width - 1),
            (y * s.height / Panel.HEIGHT).toInt().coerceIn(0, s.height - 1),
            buttons,
        )
    }

    override fun onStick(x: Float, y: Float) = onPointer(x, y, buttons)

    override fun onWheel(direction: Int) = wheel(direction)

    private fun wheel(direction: Int) {
        if (screen == null) return
        onPointer(x, y, buttons or if (direction > 0) WHEEL_UP else WHEEL_DOWN)
        onPointer(x, y, buttons and (WHEEL_UP or WHEEL_DOWN).inv())
    }

    private fun press(keysym: Int) {
        client?.key(keysym, true)
        client?.key(keysym, false)
    }

    override fun onRawKey(event: KeyEvent): Boolean {
        if (screen == null) return false
        val down = event.action == KeyEvent.ACTION_DOWN
        if (event.isCtrlPressed && event.isAltPressed && down && event.keyCode == KeyEvent.KEYCODE_M) {
            releaseAll()
            host.pop()
            return true
        }
        if (!down) {
            heldKeys.remove(event.keyCode)?.let { client?.key(it, false) }
            return true
        }
        // The letter itself; the desktop learns about Ctrl and Alt separately.
        val letter = event.getUnicodeChar(event.metaState and CTRL_ALT.inv())
        val sym = heldKeys[event.keyCode] ?: VncClient.keysym(event.keyCode, letter) ?: return false
        heldKeys[event.keyCode] = sym
        client?.key(sym, true)
        return true
    }

    private fun releaseAll() {
        heldKeys.values.forEach { client?.key(it, false) }
        heldKeys.clear()
        if (buttons != 0) onPointer(x, y, 0)
    }

    private fun openTermux(setUp: Boolean) {
        val activity = host.activity
        val termux = activity.packageManager.getLaunchIntentForPackage(TERMUX)
        if (termux == null) {
            android.widget.Toast.makeText(activity, "Install Termux first (F-Droid)", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val clip = ClipData.newPlainText("Fedora", if (setUp) setupCommand() else "fedora")
        if (setUp) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) // no preview of the password
            }
        }
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        activity.startActivity(termux)
    }

    /** The whole script travels in the command, so it always matches this app. */
    private fun setupCommand(): String {
        val packed = ByteArrayOutputStream()
        GZIPOutputStream(packed).use { zip ->
            host.activity.assets.open("fedora-setup.sh").use { it.copyTo(zip) }
        }
        val text = Base64.encodeToString(packed.toByteArray(), Base64.NO_WRAP)
        return "echo $text | base64 -d | gzip -d > ~/.shineview-fedora.sh && bash ~/.shineview-fedora.sh $password"
    }

    private companion object {
        const val PORT = 5907
        const val RETRY_MS = 2_000L
        const val START_MS = 90_000L
        const val TERMUX = GameApps.TERMUX
        const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        const val LEFT = 1
        const val RIGHT = 4
        const val WHEEL_UP = 8
        const val WHEEL_DOWN = 16
        const val CTRL_ALT = KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON
    }
}
