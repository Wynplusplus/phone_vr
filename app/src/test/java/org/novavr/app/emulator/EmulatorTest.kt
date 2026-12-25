/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.emulator

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.novavr.app.pad.Pad
import org.novavr.app.terminal.TermuxSystem
import org.novavr.app.theater.TerminalPage

class EmulatorTest {
    @Test
    fun `files belong to one console`() {
        assertEquals(GameSystem.SNES, GameSystem.of("Game (E).SFC"))
        assertEquals(GameSystem.PSX, GameSystem.of("disc.cue"))
        assertNull(GameSystem.of("disc.bin"))
        assertNull(GameSystem.of("noextension"))
        val all = GameSystem.entries.flatMap { it.extensions }
        assertEquals(all.size, all.toSet().size)
    }

    @Test
    fun `titles lose region tags`() {
        assertEquals("My Game", gameTitle("My_Game (Europe) [!].nes"))
        assertEquals("(Demo)", gameTitle("(Demo).nes"))
    }

    @Test
    fun `cue sheets name their tracks`() {
        val cue = "FILE \"Some Game (Track 1).bin\" BINARY\r\n  TRACK 01 MODE2/2352\r\nFILE dir\\two.bin BINARY\n"
        assertEquals(listOf("Some Game (Track 1).bin", "two.bin"), cueTracks(cue))
    }

    @Test
    fun `face buttons go by position`() {
        // The lower button is B on a Super Nintendo pad, on every brand.
        assertEquals(KeyEvent.KEYCODE_BUTTON_B, retroKey(KeyEvent.KEYCODE_BUTTON_A, Pad.CONFIRM, emptyMap()))
        assertEquals(KeyEvent.KEYCODE_BUTTON_B, retroKey(KeyEvent.KEYCODE_BUTTON_A, Pad.BACK, emptyMap()))
        val nintendo = mapOf(
            KeyEvent.KEYCODE_BUTTON_A to Pad.BACK, KeyEvent.KEYCODE_BUTTON_B to Pad.CONFIRM,
            KeyEvent.KEYCODE_BUTTON_X to Pad.RECENTER, KeyEvent.KEYCODE_BUTTON_Y to Pad.SEARCH, KeyEvent.KEYCODE_BUTTON_L1 to Pad.L,
        )
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, retroKey(KeyEvent.KEYCODE_BUTTON_B, Pad.CONFIRM, nintendo))
    }

    @Test
    fun `an oddly numbered controller goes by its letters`() {
        val odd = mapOf(
            KeyEvent.KEYCODE_BUTTON_C to Pad.CONFIRM, KeyEvent.KEYCODE_BUTTON_B to Pad.BACK,
            KeyEvent.KEYCODE_BUTTON_X to Pad.SEARCH, KeyEvent.KEYCODE_BUTTON_A to Pad.RECENTER,
        )
        assertEquals(KeyEvent.KEYCODE_BUTTON_A, retroKey(KeyEvent.KEYCODE_BUTTON_C, Pad.CONFIRM, odd))
        assertEquals(KeyEvent.KEYCODE_BUTTON_Y, retroKey(KeyEvent.KEYCODE_BUTTON_A, Pad.RECENTER, odd))
    }

    @Test
    fun `terminal reads links and control keys`() {
        assertEquals("../lib/a" to "bin/b", TermuxSystem.symlink("../lib/a←./bin/b"))
        assertNull(TermuxSystem.symlink("broken"))
        assertEquals("\u0003", TerminalPage.controlCode('c'.code))
        assertNull(TerminalPage.controlCode('1'.code))
    }
}
