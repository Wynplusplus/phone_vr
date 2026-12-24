/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import org.novavr.app.laptop.Laptop
import org.novavr.app.laptop.LaptopDiscovery
import org.novavr.app.laptop.LaptopPairings
import org.novavr.app.laptop.LaptopStream
import org.novavr.app.pad.Pad

/** Lists laptops on the network and asks for the pairing code when needed. */
class LaptopPage(host: TheaterHost) : Page(host) {
    private val pairings = LaptopPairings(host.activity)
    private val laptops = LinkedHashMap<String, Laptop>()
    private var focus = 0
    private var discovery: LaptopDiscovery? = null

    override fun onShow() {
        discovery = LaptopDiscovery(pairings.manualHost) { found ->
            host.activity.runOnUiThread {
                if (laptops.put(found.id, found) != found) host.invalidate()
            }
        }.also { it.start() }
    }

    override fun onHide() {
        discovery?.stop()
        discovery = null
    }

    override fun draw(p: Painter) {
        p.background()
        p.frame("Laptop", if (laptops.isEmpty()) "Y  Type its address     B  Back" else "A  Connect     X  Forget pairing     Y  Type an address     B  Back")
        if (laptops.isEmpty()) {
            val y = p.paragraph("Looking for your laptop…", 56f, 180f, 40f, bold = true)
            p.paragraph(
                "Start “ShineView Laptop” on the computer and make sure it uses the same Wi-Fi as this phone.\n" +
                    "Still nothing after a few seconds? Press Y and type the address shown on the laptop.",
                56f, y + 20f, 34f, Painter.DIM,
            )
            return
        }
        laptops.values.forEachIndexed { i, laptop ->
            val y = 130f + i * 124f
            p.box(56f, y, 1168f, 108f, if (i == focus) Painter.CARD_FOCUS else Painter.CARD)
            if (i == focus) p.focusRing(56f, y, 1168f, 108f)
            p.target(56f, y, 1168f, 108f, hover = { focus = i }) { focus = i; onPad(Pad.CONFIRM) }
            p.text(laptop.name, 92f, y + 68f, 42f, bold = true, maxWidth = 760f)
            val paired = pairings.token(laptop.id) != null
            p.text(
                if (paired) "Paired" else "New", 1188f, y + 66f, 32f, if (paired) Painter.GOOD else Painter.DIM,
                align = android.graphics.Paint.Align.RIGHT,
            )
        }
    }

    override fun onPad(pad: Pad): Boolean {
        val list = laptops.values.toList()
        when (pad) {
            Pad.UP -> focus = (focus - 1).coerceAtLeast(0)
            Pad.DOWN -> focus = (focus + 1).coerceIn(0, (list.size - 1).coerceAtLeast(0))
            Pad.RECENTER -> host.push(
                KeyboardPage(host, "Laptop address") { pairings.manualHost = it.replace(" ", "") },
            )
            Pad.SEARCH -> list.getOrNull(focus)?.let { pairings.forget(it.id) }
            Pad.CONFIRM -> list.getOrNull(focus)?.let {
                if (pairings.token(it.id) != null) host.push(LaptopScreenPage(host, it, null)) else askCode(host, it)
            }
            else -> return false
        }
        return true
    }

    companion object {
        fun askCode(host: TheaterHost, laptop: Laptop) = host.push(
            KeyboardPage(host, "Code shown on ${laptop.name}", digits = true, maxLength = 6) { code ->
                host.push(LaptopScreenPage(host, laptop, code))
            },
        )
    }
}

class LaptopScreenPage(host: TheaterHost, private val laptop: Laptop, private var code: String?) : Page(host) {
    private val pairings = LaptopPairings(host.activity)
    private var stream: LaptopStream? = null
    private var live = false
    private var message: String? = null
    private var needsCode = false

    override val showsContent get() = live
    override val showsPanel get() = !live

    override fun onShow() = connect()
    override fun onHide() = disconnect()

    private fun connect() {
        live = false
        message = null
        lateinit var mine: LaptopStream
        fun ifCurrent(action: () -> Unit) = host.activity.runOnUiThread {
            if (stream === mine) {
                action()
                host.invalidate()
            }
        }
        mine = LaptopStream(
            laptop, pairings, code, host.content.surface,
            object : LaptopStream.Listener {
                override fun onStarted(width: Int, height: Int) = ifCurrent {
                    code = null // paired now; reconnects use the token
                    host.content.setBufferSize(width, height)
                    live = true
                }

                override fun onStopped(message: String, needsCode: Boolean) = ifCurrent {
                    live = false
                    this@LaptopScreenPage.message = message
                    this@LaptopScreenPage.needsCode = needsCode
                    if (needsCode) pairings.forget(laptop.id)
                }
            },
        )
        stream = mine
        mine.start()
    }

    private fun disconnect() {
        val s = stream ?: return
        stream = null
        live = false
        s.close()
    }

    override fun draw(p: Painter) {
        p.background()
        val m = message
        p.frame(laptop.name, if (m == null) "B  Cancel" else "A  Try again     B  Back")
        if (m == null) {
            val y = p.paragraph("Connecting…", 56f, 200f, 42f, bold = true)
            p.paragraph("If the laptop asks which screen to share, choose one there.", 56f, y + 16f, 34f, Painter.DIM)
        } else {
            p.paragraph(m, 56f, 200f, 38f)
        }
    }

    override fun onPad(pad: Pad): Boolean {
        if (pad != Pad.CONFIRM || message == null) return false
        if (needsCode) {
            host.pop()
            LaptopPage.askCode(host, laptop)
        } else {
            disconnect()
            connect()
        }
        return true
    }
}
