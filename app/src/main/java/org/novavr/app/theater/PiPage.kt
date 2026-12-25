/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import org.novavr.app.pad.Pad
import org.novavr.app.pi.PiPairing
import org.novavr.app.pi.PiStream

/** The Raspberry Pi's screen. Its keyboard and mouse are plugged into the Pi itself. */
class PiPage(host: TheaterHost) : Page(host) {
    private val pairing = PiPairing(host.activity)
    private var stream: PiStream? = null
    private var live = false
    private var message: String? = null

    override val showsContent get() = live
    override val showsPanel get() = !live

    override fun onShow() {
        if (pairing.pi == null) {
            // Makes the key that tools/pair-pi.sh asks for.
            kotlin.concurrent.thread { runCatching { pairing.privateKey() } }
            return
        }
        lateinit var mine: PiStream
        mine = PiStream(pairing, host.content) { live, message ->
            host.activity.runOnUiThread {
                if (stream === mine) {
                    this.live = live
                    this.message = message
                    host.invalidate()
                }
            }
        }
        stream = mine
        mine.start()
    }

    override fun onHide() {
        val s = stream ?: return
        stream = null
        live = false
        s.close()
    }

    override fun draw(p: Painter) {
        p.background()
        p.frame(pairing.pi?.name ?: "Raspberry Pi", "B  Back")
        if (pairing.pi == null) {
            p.paragraph("No Raspberry Pi is set up yet. Run tools/pair-pi.sh on the computer, with this phone connected by USB.", 56f, 200f, 38f)
            return
        }
        val y = p.paragraph("Looking for the Raspberry Pi…", 56f, 200f, 42f, bold = true)
        p.paragraph(
            (message?.let { "$it Trying again by itself.\n" } ?: "") +
                "The Pi has to be on and connected to this phone's hotspot, or to the same Wi-Fi.",
            56f, y + 16f, 34f, Painter.DIM,
        )
    }

    override fun onPad(pad: Pad) = false
}
