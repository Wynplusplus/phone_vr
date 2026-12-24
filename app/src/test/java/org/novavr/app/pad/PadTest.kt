package org.novavr.app.pad

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PadTest {
    private val actions = ArrayList<ChordAction>()
    private val chords = ChordDetector { actions += it }
    private val x = KeyEvent.KEYCODE_BUTTON_MODE
    private fun press(key: Int, pad: Pad?) = chords.onKey(key, pad, true)
    private fun release(key: Int, pad: Pad?) = chords.onKey(key, pad, false)

    @Test fun `confirm is the printed A on both layouts`() {
        assertEquals(Pad.CONFIRM, defaultPad(KeyEvent.KEYCODE_BUTTON_B, true))
        assertEquals(Pad.BACK, defaultPad(KeyEvent.KEYCODE_BUTTON_A, true))
        assertEquals(Pad.CONFIRM, defaultPad(KeyEvent.KEYCODE_BUTTON_A, false))
        assertEquals(Pad.BACK, defaultPad(KeyEvent.KEYCODE_BUTTON_B, false))
    }

    @Test fun `X and Y are the printed letters on both layouts`() {
        assertEquals(Pad.SEARCH, defaultPad(KeyEvent.KEYCODE_BUTTON_Y, true))
        assertEquals(Pad.RECENTER, defaultPad(KeyEvent.KEYCODE_BUTTON_X, true))
        assertEquals(Pad.SEARCH, defaultPad(KeyEvent.KEYCODE_BUTTON_X, false))
        assertEquals(Pad.RECENTER, defaultPad(KeyEvent.KEYCODE_BUTTON_Y, false))
    }

    @Test fun `keyboard shortcuts do not clash with arrows and enter`() {
        assertEquals(Pad.CONFIRM, keyboardPad(KeyEvent.KEYCODE_SPACE))
        assertEquals(Pad.BACK, keyboardPad(KeyEvent.KEYCODE_DEL))
        assertEquals(Pad.CONFIRM, defaultPad(KeyEvent.KEYCODE_ENTER, false))
        assertNull(keyboardPad(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test fun `clones are recognised by name or vendor`() {
        assertTrue(isNintendoLayout(0x057e, "Gamepad"))
        assertTrue(isNintendoLayout(1, "Pro Controller"))
        assertFalse(isNintendoLayout(0x045e, "Xbox Wireless Controller"))
    }

    @Test fun `learned mapping survives storage`() {
        val m = mapOf(96 to Pad.BACK, 98 to Pad.HOME)
        assertEquals(m, PadMappings.decode(PadMappings.encode(m)))
        assertTrue(PadMappings.decode("junk,1=NOPE,=,x=UP").isEmpty())
    }

    @Test fun `stick needs a clear push and does not flutter`() {
        val a = PadAxes()
        assertTrue(a.update(0.5f, 0f, 0f, 0f).isEmpty())
        assertEquals(listOf(Pad.RIGHT), a.update(0.7f, 0.1f, 0f, 0f))
        assertTrue(a.update(0.5f, 0f, 0f, 0f).isEmpty())
        assertEquals(Pad.RIGHT, a.held)
        a.update(0.1f, 0f, 0f, 0f)
        assertNull(a.held)
        assertEquals(listOf(Pad.ZR), a.update(0f, 0f, 0f, 1f))
        assertTrue(a.update(0f, 0f, 0f, 0.9f).isEmpty())
    }

    @Test fun `game keeps every ordinary press`() {
        assertFalse(press(96, Pad.CONFIRM)); assertFalse(release(96, Pad.CONFIRM))
        assertFalse(press(102, Pad.L)); assertFalse(release(102, Pad.L))
        assertTrue(actions.isEmpty())
    }

    @Test fun `home alone recentres, with others it does not`() {
        assertTrue(press(x, Pad.HOME)); assertTrue(release(x, Pad.HOME))
        assertEquals(listOf(ChordAction.RECENTER), actions)
        actions.clear()
        press(x, Pad.HOME)
        assertTrue(press(103, Pad.R)); assertTrue(press(103, Pad.R)); release(x, Pad.HOME)
        assertTrue("key-up must be withheld too", release(103, Pad.R))
        assertEquals(listOf(ChordAction.BIGGER), actions)
    }

    @Test fun `both sticks work as a modifier for pads without home`() {
        val l = KeyEvent.KEYCODE_BUTTON_THUMBL; val r = KeyEvent.KEYCODE_BUTTON_THUMBR
        assertFalse(press(l, null)); assertFalse(press(r, null))
        assertTrue(press(108, Pad.MENU))
        assertEquals(listOf(ChordAction.RECENTER, ChordAction.MENU), actions)
        release(l, null); release(r, null); assertTrue(release(108, Pad.MENU))
        assertFalse(press(108, Pad.MENU))
    }
}
