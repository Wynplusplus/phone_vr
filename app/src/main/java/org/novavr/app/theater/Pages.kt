/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.app.Activity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.novavr.app.input.accessibility.VrLauncher
import org.novavr.app.mirror.MirrorSource
import org.novavr.app.mirror.MirrorState
import org.novavr.app.mirror.MirrorStatus
import org.novavr.app.mirror.ScreenMirrorService
import org.novavr.app.pi.PiPairing
import android.view.KeyEvent
import org.novavr.app.pad.Pad
import org.novavr.app.settings.VRSettings
import org.novavr.app.settings.VRSettingsRepository
import org.novavr.app.vr.WindowPlacement
import org.novavr.app.windows.AppWindows
import kotlin.math.roundToInt

/** What pages may ask of the headset shell. */
interface TheaterHost {
    val activity: Activity
    val scope: CoroutineScope
    val settings: VRSettingsRepository
    /** Video output of players and decoders, shown on the virtual screen. */
    val content: MirrorSource
    fun push(page: Page)
    fun pop()
    /** Restarts the current page's work after its input changed. */
    fun refresh()
    /** Redraw the current page. */
    fun invalidate()
    /** Asks which app to share; [packageName] is the one the player chose here. */
    fun startGame(packageName: String?)
    fun resumeGame()
    fun endGame()
    /** What a button does outside the pages: recentre, screen size and distance. */
    fun adjust(pad: Pad)
    fun chooseGameFolder()
    /** Where the user looks, in degrees to the right. */
    val gazeDegrees: Float
    /** How wide a floating window looks, in degrees. */
    fun windowDegrees(aspect: Float, scale: Float): Float
    /** To the phone's home screen. */
    fun leaveVr()
}

/** One in-headset screen. All calls on the main thread. */
abstract class Page(protected val host: TheaterHost) {
    /** The page shows [TheaterHost.content] behind its panel. */
    open val showsContent = false
    open val showsPanel = true
    /** Floating app windows, shown instead of the virtual screen. */
    open val windows: List<WindowPlacement> = emptyList()
    open fun onShow() = Unit
    /** Covered by another page, or VR paused. */
    open fun onHide() = Unit
    open fun onClose() = Unit
    abstract fun draw(p: Painter)
    /** @return true if handled; unhandled BACK leaves the page. */
    abstract fun onPad(pad: Pad): Boolean
    /** A key of a real keyboard, before its menu meaning. @return true if used. */
    open fun onKey(event: KeyEvent): Boolean = false
    /** Mouse click outside every target. */
    open fun onClick() = Unit
    open fun onMouseMove() = Unit
    /** The page gets the pointer itself ([onPointer], [onPadButton], [onRawKey]) instead of targets. */
    open val wantsPointer = false
    /** Position on the panel; [buttons] bit 0 = left, 1 = middle, 2 = right. */
    open fun onPointer(x: Float, y: Float, buttons: Int) = Unit
    /** The controller moved the pointer; its buttons come through [onPadButton]. */
    open fun onStick(x: Float, y: Float) = Unit
    open fun onPadButton(pad: Pad, down: Boolean) = Unit
    /** Presses and releases of a real keyboard. @return true if used. */
    open fun onRawKey(event: KeyEvent): Boolean = false
    /** The page plays a game: it gets the controller as it is, through [onGameKey] and [onGameMotion]. */
    open val wantsGamepad = false
    /** @return true if used. */
    open fun onGameKey(event: KeyEvent, pad: Pad?): Boolean = false
    open fun onGameMotion(event: android.view.MotionEvent) = Unit
    /** Mouse wheel: 1 = up, -1 = down. */
    open fun onWheel(direction: Int) {
        onPad(if (direction > 0) Pad.UP else Pad.DOWN)
    }
}

class HomePage(host: TheaterHost) : Page(host) {
    private val paired = PiPairing(host.activity).pi != null
    private val columns = if (paired) 5 else 4
    private val tiles = listOfNotNull(
        if (paired) Triple("Pi", "Your Pi's desktop", { h: TheaterHost -> PiPage(h) }) else null,
        Triple("Games", "Console games, emulators", { h: TheaterHost -> GamesPage(h) }),
        Triple("YouTube", "Search and watch, no account", ::YouTubePage),
        Triple("My media", "Videos and music on this phone", { h: TheaterHost -> MediaPage(h) }),
        Triple("Apps", "Any app, in floating windows", { h: TheaterHost -> GamesPage(h, all = true) }),
        Triple("Laptop", "Mirror your computer's screen", ::LaptopPage),
        Triple("Terminal", "Linux command line", ::TerminalPage),
        Triple("Settings", "Screen size, focus and lenses", ::SettingsPage),
        Triple("Phone", "Leave VR, to the home screen", null),
    )
    private var focus = 0

    override fun draw(p: Painter) {
        p.background()
        p.frame("ShineView", "A  Open     Y  Recentre     L / R  Screen size     ZL / ZR  Distance")
        tiles.forEachIndexed { i, (title, subtitle) ->
            val w = (1200f - 20f * columns) / columns
            val x = 50f + i % columns * (w + 20f)
            val y = 130f + i / columns * 252f
            p.box(x, y, w, 226f, if (i == focus) Painter.CARD_FOCUS else Painter.CARD)
            if (i == focus) p.focusRing(x, y, w, 226f)
            p.target(x, y, w, 226f, hover = { focus = i }) { focus = i; onPad(Pad.CONFIRM) }
            p.text(title, x + 26f, y + 96f, if (paired) 38f else 46f, bold = true, maxWidth = w - 40f)
            p.paragraph(subtitle, x + 26f, y + 140f, if (paired) 24f else 28f, Painter.DIM, maxWidth = w - 40f, maxLines = 3)
        }
    }

    override fun onPad(pad: Pad): Boolean {
        when (pad) {
            Pad.LEFT -> if (focus % columns > 0) focus--
            Pad.RIGHT -> if (focus % columns < columns - 1 && focus < tiles.lastIndex) focus++
            Pad.UP -> if (focus >= columns) focus -= columns
            Pad.DOWN -> if (focus < columns) focus = (focus + columns).coerceAtMost(tiles.lastIndex)
            Pad.CONFIRM -> tiles[focus].third?.let { host.push(it(host)) } ?: host.leaveVr()
            Pad.SEARCH -> host.push(YouTubePage(host))
            Pad.MENU -> host.push(SettingsPage(host))
            Pad.BACK -> return true // leave through the phone, not by accident
            else -> return false
        }
        return true
    }
}

/** Installed emulators and games. A game left through the menu stays paused and can be resumed. */
class GamesPage(host: TheaterHost, private val all: Boolean = false) : Page(host) {

    private val store = GameApps(host.activity)
    private var apps: List<GameApp>? = null
    private var focus = 0
    private var firstRow = 0

    private sealed interface Tile
    private data object Resume : Tile
    private data object Console : Tile
    private class App(val app: GameApp) : Tile
    private data object Other : Tile
    private data object Windows : Tile

    private val running get() = MirrorStatus.state.value is MirrorState.Active

    private fun tiles(): List<Tile> = buildList {
        if (running && !all) add(Resume)
        if (all && AppWindows.list.isNotEmpty()) add(Windows)
        if (!all) add(Console)
        apps?.forEach { add(App(it)) }
        if (!all) add(Other)
    }

    override fun onShow() {
        host.scope.launch {
            apps = withContext(Dispatchers.IO) { store.installed(all) }
            host.invalidate()
        }
    }

    override fun draw(p: Painter) {
        p.background()
        p.frame(if (all) "Apps" else "Games", if (all) {
            if (AppWindows.available) "A  Open as floating window     X  Full screen     B  Back"
            else "A  Open full screen     X  Set up floating windows     B  Back"
        } else if (running) "A  Open     X  End paused game     B  Back" else "A  Open     B  Back")
        val tiles = tiles()
        if (tiles.isEmpty() || apps == null) return // still loading
        focus = focus.coerceIn(tiles.indices)
        val row = focus / COLUMNS
        firstRow = firstRow.coerceIn((row - 1).coerceAtLeast(0), row)
        for (slot in 0 until COLUMNS * 2) {
            val i = firstRow * COLUMNS + slot
            val tile = tiles.getOrNull(i) ?: break
            val x = 56f + slot % COLUMNS * 398f
            val y = 122f + slot / COLUMNS * 268f
            p.box(x, y, 372f, 246f, if (i == focus) Painter.CARD_FOCUS else Painter.CARD)
            if (i == focus) p.focusRing(x, y, 372f, 246f)
            p.target(x, y, 372f, 246f, hover = { focus = i }) { focus = i; onPad(Pad.CONFIRM) }
            val (title, subtitle) = when (tile) {
                Resume -> "Resume" to (ScreenMirrorService.sessionApp?.let(store::name) ?: "Paused game")
                Console -> "Console games" to "Built-in emulator"
                is App -> tile.app.name to tile.app.subtitle
                Other -> "All apps" to "Any app on the phone"
                Windows -> "Open windows" to AppWindows.list.joinToString { it.title }
            }
            when (tile) {
                Resume -> p.text("▶", x + 186f, y + 118f, 96f, Painter.GOOD, align = android.graphics.Paint.Align.CENTER)
                Console -> drawGamepad(p, x + 186f, y + 78f)
                is App -> tile.app.icon?.let { p.bitmap(it, x + 130f, y + 22f, 112f, 112f) }
                Windows -> { p.box(x + 96f, y + 30f, 120f, 78f, Painter.ACCENT, 12f); p.box(x + 156f, y + 58f, 120f, 78f, Painter.TEXT, 12f) }
                Other -> p.text("+", x + 186f, y + 118f, 110f, Painter.DIM, align = android.graphics.Paint.Align.CENTER)
            }
            val center = android.graphics.Paint.Align.CENTER
            p.text(title, x + 186f, y + 180f, 36f, bold = true, maxWidth = 340f, align = center)
            p.text(subtitle, x + 186f, y + 220f, 26f, Painter.DIM, maxWidth = 340f, align = center)
        }
    }

    private fun openFullScreen(app: GameApp) {
        if (VrLauncher.current != null) host.startGame(app.packageName) else host.push(StartGamePage(host, app))
    }

    private fun drawGamepad(p: Painter, x: Float, y: Float) {
        p.box(x - 80f, y - 42f, 160f, 84f, Painter.ACCENT, 42f)
        p.box(x - 58f, y - 7f, 42f, 14f, Painter.CARD, 4f)
        p.box(x - 44f, y - 21f, 14f, 42f, Painter.CARD, 4f)
        p.box(x + 14f, y - 2f, 20f, 20f, Painter.CARD, 10f)
        p.box(x + 38f, y - 18f, 20f, 20f, Painter.CARD, 10f)
    }

    override fun onPad(pad: Pad): Boolean {
        val tiles = tiles()
        if (tiles.isEmpty()) return false
        when (pad) {
            Pad.LEFT -> if (focus > 0) focus--
            Pad.RIGHT -> if (focus < tiles.lastIndex) focus++
            Pad.UP -> if (focus >= COLUMNS) focus -= COLUMNS
            Pad.DOWN -> focus = (focus + COLUMNS).coerceAtMost(tiles.lastIndex)
            Pad.CONFIRM -> when (val tile = tiles[focus.coerceIn(tiles.indices)]) {
                Resume -> host.resumeGame()
                Console -> host.push(LibraryPage(host))
                Windows -> host.push(WindowsPage(host))
                is App -> if (all && AppWindows.available) {
                    host.push(WindowsPage(host, open = tile.app))
                } else if (running && ScreenMirrorService.sessionApp == tile.app.packageName) {
                    host.resumeGame()
                } else {
                    openFullScreen(tile.app)
                }
                Other -> host.push(GamesPage(host, all = true))
            }
            Pad.SEARCH -> if (!all) {
                if (running) host.endGame()
            } else if (!AppWindows.available) {
                host.push(WindowSetupPage(host))
            } else {
                (tiles[focus.coerceIn(tiles.indices)] as? App)?.let { openFullScreen(it.app) }
            }
            else -> return false
        }
        return true
    }

    private companion object {
        const val COLUMNS = 3
    }
}

/** Without "Controller shortcuts" the player has to answer Android's dialog on the phone. */
class StartGamePage(host: TheaterHost, private val app: GameApp) : Page(host) {
    override fun draw(p: Painter) {
        val name = app.name
        p.background()
        p.frame("Open $name", "A  Start     B  Back")
        app.icon?.let { p.bitmap(it, 1100f, 32f, 112f, 112f) }
        var y = p.paragraph("Take the phone out of the headset for this step:", 56f, 176f, 34f) + 16f
        listOf(
            "1.  Press A or tap the screen.",
            "2.  Choose “A single app”, then Start or Next.",
            "3.  Tap $name, the first one shown, and put the phone back in.",
        ).forEach { y = p.paragraph(it, 56f, y, 38f, bold = true, maxLines = 2) + 8f }
        p.paragraph(
            "To skip these steps from now on, turn on “Controller shortcuts” once in ShineView on the phone. ShineView then opens apps by itself, and Home and + brings you back to this menu.",
            56f, y + 24f, 28f, Painter.DIM,
        )
    }

    override fun onClick() = host.startGame(app.packageName)

    override fun onPad(pad: Pad): Boolean {
        if (pad != Pad.CONFIRM) return false
        host.startGame(app.packageName)
        return true
    }
}

/** Lens tuning by eye: a cross shows a double image, straight lines show wrong lens correction. */
class FitPage(host: TheaterHost) : Page(host) {
    override fun draw(p: Painter) {
        p.background()
        for (i in 0..16) p.box(i * 80f - 1.5f, 0f, 3f, 720f, Painter.CARD_FOCUS, 0f)
        for (i in 0..9) p.box(0f, i * 80f - 1.5f, 1280f, 3f, Painter.CARD_FOCUS, 0f)
        p.box(637f, 200f, 6f, 320f, Painter.TEXT, 0f)
        p.box(480f, 357f, 320f, 6f, Painter.TEXT, 0f)
        val s = host.settings.current
        val center = android.graphics.Paint.Align.CENTER
        p.box(140f, 30f, 1000f, 150f, Painter.CARD)
        p.text("Turn the headset's wheels until this is sharp", 640f, 84f, 38f, bold = true, align = center)
        p.text("Then press or swipe the arrows. X = reset, B = done", 640f, 142f, 32f, align = center)
        p.box(140f, 540f, 1000f, 150f, Painter.CARD)
        p.text("‹ ›  until there is only one cross:  %.0f mm".format(spacing(s)), 640f, 598f, 34f, bold = true, align = center)
        p.text("Up / Down  until lines are straight:  ${(s.distortionScale * 100).roundToInt()} %", 640f, 656f, 34f, bold = true, align = center)
    }

    private fun spacing(s: VRSettings) = s.lensSeparationMm ?: VRSettings.DEFAULT_LENS_SEPARATION_MM

    override fun onPad(pad: Pad): Boolean {
        when (pad) {
            Pad.LEFT -> host.settings.update { it.copy(lensSeparationMm = spacing(it) - 1f) }
            Pad.RIGHT -> host.settings.update { it.copy(lensSeparationMm = spacing(it) + 1f) }
            Pad.UP -> host.settings.update { it.copy(distortionScale = it.distortionScale + 0.1f) }
            Pad.DOWN -> host.settings.update { it.copy(distortionScale = it.distortionScale - 0.1f) }
            Pad.SEARCH -> host.settings.update {
                it.copy(lensSeparationMm = null, lensDistanceMm = null, distortionScale = 1f)
            }
            Pad.CONFIRM -> Unit
            else -> return false
        }
        return true
    }

    override fun onWheel(direction: Int) {
        onPad(if (direction > 0) Pad.RIGHT else Pad.LEFT)
    }
}

class SettingsPage(host: TheaterHost) : Page(host) {
    private class Row(val title: String, val value: (VRSettings) -> String, val change: (VRSettings, Int) -> VRSettings)

    private val rows = listOf(
        Row("Screen size", { "${it.screenDiagonalInches.roundToInt()} inch" }) { s, d ->
            s.copy(screenDiagonalInches = s.screenDiagonalInches + d * VRSettings.DIAGONAL_STEP)
        },
        Row("Screen distance", { "%.2f m".format(it.screenDistanceMeters) }) { s, d ->
            s.copy(screenDistanceMeters = s.screenDistanceMeters + d * VRSettings.DISTANCE_STEP)
        },
        Row("Double image?  Lens spacing", { "%.0f mm".format(it.lensSeparationMm ?: VRSettings.DEFAULT_LENS_SEPARATION_MM) }) { s, d ->
            s.copy(lensSeparationMm = (s.lensSeparationMm ?: VRSettings.DEFAULT_LENS_SEPARATION_MM) + d)
        },
        Row("Curved edges?  Lens correction", { "${(it.distortionScale * 100).roundToInt()} %" }) { s, d ->
            s.copy(distortionScale = s.distortionScale + d * 0.1f)
        },
        Row("Lens to phone distance", { "%.0f mm".format(it.lensDistanceMm ?: VRSettings.DEFAULT_LENS_DISTANCE_MM) }) { s, d ->
            s.copy(lensDistanceMm = (s.lensDistanceMm ?: VRSettings.DEFAULT_LENS_DISTANCE_MM) + d)
        },
        Row("Smoother motion (uses more battery)", { if (it.preferHighRefreshRate) "On" else "Off" }) { s, _ ->
            s.copy(preferHighRefreshRate = !s.preferHighRefreshRate)
        },
        Row("Game picture quality", { "${(it.mirrorResolutionScale * 100).roundToInt()} %" }) { s, d ->
            s.copy(mirrorResolutionScale = s.mirrorResolutionScale + d * 0.25f)
        },
        Row("Mouse in games", { if (it.directMouse) "Direct (PC games)" else "Pointer + taps" }) { s, _ ->
            s.copy(directMouse = !s.directMouse)
        },
        Row("YouTube quality", { "${it.maxVideoHeight}p" }) { s, d ->
            val steps = listOf(480, 720, 1080)
            s.copy(maxVideoHeight = steps[(steps.indexOf(s.maxVideoHeight) + d).coerceIn(0, 2)])
        },
        Row("Recentre when looking away", { if (it.autoRecenter) "On" else "Off" }) { s, _ ->
            s.copy(autoRecenter = !s.autoRecenter)
        },
    )
    private var focus = 0

    override fun draw(p: Painter) {
        p.background()
        p.frame("Settings", "Left / Right  Change     X  Fit headset     B  Back")
        val s = host.settings.current
        rows.forEachIndexed { i, row ->
            val y = 108f + i * 55f
            if (i == focus) p.box(44f, y, 1192f, 53f, Painter.CARD_FOCUS, 14f)
            p.text(row.title, 68f, y + 38f, 32f, maxWidth = 800f)
            p.target(44f, y, 1192f, 55f, hover = { focus = i }) { at ->
                focus = i
                onPad(if (at < 0.9f) Pad.LEFT else Pad.RIGHT)
            }
            val v = row.value(s)
            p.text(if (i == focus) "‹  $v  ›" else v, 1212f, y + 38f, 32f, bold = i == focus, align = android.graphics.Paint.Align.RIGHT)
        }
    }

    override fun onPad(pad: Pad): Boolean {
        when (pad) {
            Pad.UP -> focus = (focus + rows.size - 1) % rows.size
            Pad.DOWN -> focus = (focus + 1) % rows.size
            Pad.LEFT -> host.settings.update { rows[focus].change(it, -1) }
            Pad.RIGHT, Pad.CONFIRM -> host.settings.update { rows[focus].change(it, 1) }
            Pad.SEARCH -> host.push(FitPage(host))
            else -> return false
        }
        return true
    }
}

/** Full keyboard, or digits only for the pairing code. */
class KeyboardPage(
    host: TheaterHost,
    private val title: String,
    private val digits: Boolean = false,
    private val maxLength: Int = 80,
    initial: String = "",
    /** For a terminal: + alone is Enter, ZL is Ctrl+C. */
    private val terminal: Boolean = false,
    private val onCancel: () -> Unit = {},
    private val onDone: (String) -> Unit,
) : Page(host) {
    private var layer = 0
    private val rows get() = if (digits) DIGITS else LAYERS[layer]
    private var text = initial
    private var row = if (digits) 0 else 1
    private var col = 0

    override fun draw(p: Painter) {
        p.background()
        p.frame(title, "A  Type    X  Delete    Y  Space    +  Done    B  Cancel" +
            (if (digits) "" else "    L / R  ABC, /_$") + if (terminal) "    ZL  Ctrl+C" else "")
        p.box(56f, 112f, 1168f, 84f, Painter.CARD)
        p.text(text + "|", 84f, 168f, 44f, bold = true)
        rows.forEachIndexed { r, keys ->
            val left = 640f - keys.length * 56f
            keys.forEachIndexed { c, key ->
                val x = left + c * 112f
                val y = 220f + r * 88f
                val on = r == row && c == col
                p.box(x + 4, y, 104f, 80f, if (on) Painter.CARD_FOCUS else Painter.CARD, 14f)
                if (on) p.focusRing(x + 4, y, 104f, 80f, 18f)
                p.target(x, y - 4f, 112f, 88f, hover = { row = r; col = c }) { row = r; col = c; onPad(Pad.CONFIRM) }
                p.text(key.toString(), x + 56f, y + 55f, 42f, bold = on, align = android.graphics.Paint.Align.CENTER)
            }
        }
    }

    override fun onPad(pad: Pad): Boolean {
        fun vertical(d: Int) {
            // Keep the horizontal position between rows of different length.
            val centre = col - rows[row].length / 2f
            row = (row + d + rows.size) % rows.size
            col = (centre + rows[row].length / 2f).toInt().coerceIn(rows[row].indices)
        }
        when (pad) {
            Pad.UP -> vertical(-1)
            Pad.DOWN -> vertical(1)
            Pad.LEFT -> col = (col + rows[row].length - 1) % rows[row].length
            Pad.RIGHT -> col = (col + 1) % rows[row].length
            Pad.CONFIRM -> if (text.length < maxLength) {
                text += rows[row][col]
                if (digits && text.length == maxLength) done()
            }
            Pad.SEARCH -> text = text.dropLast(1)
            Pad.RECENTER -> if (!digits) text += " "
            Pad.MENU -> done()
            Pad.L, Pad.R -> if (!digits) {
                layer = (layer + if (pad == Pad.R) 1 else LAYERS.size - 1) % LAYERS.size
                col = col.coerceIn(rows[row].indices)
            }
            Pad.BACK -> { host.pop(); onCancel() }
            Pad.ZL -> if (terminal) { text = "\u0003"; done() }
            else -> return false
        }
        return true
    }

    private companion object {
        val DIGITS = listOf("123", "456", "789", "0")
        val LAYERS = listOf(
            listOf("1234567890", "qwertyuiop", "asdfghjkl", "zxcvbnm", "äöüß-.&'"),
            listOf("1234567890", "QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM", "ÄÖÜẞ-.&'"),
            listOf("1234567890", "/_-.,:;~|&", "\"'`*?!@#$", "()[]{}<>", "=+%^\\"),
        )
    }

    override fun onKey(event: KeyEvent): Boolean {
        when (event.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> done()
            KeyEvent.KEYCODE_DEL -> text = text.dropLast(1)
            else -> {
                val code = event.unicodeChar
                if (event.isCtrlPressed || code <= 0 || Character.isISOControl(code)) return false
                val typed = code.toChar()
                if (text.length < maxLength && (!digits || typed.isDigit())) {
                    text += typed
                    if (digits && text.length == maxLength) done()
                }
            }
        }
        return true
    }

    override fun onWheel(direction: Int) = Unit

    private fun done() {
        val result = if (terminal) text else text.trim()
        if (result.isEmpty() && !terminal) return
        host.pop()
        onDone(result)
        host.refresh()
    }
}
