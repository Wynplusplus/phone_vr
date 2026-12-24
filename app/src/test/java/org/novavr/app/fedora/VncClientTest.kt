package org.novavr.app.fedora

import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VncClientTest {
    @Test
    fun `pixels keep their colours and become opaque`() {
        val out = IntArray(2)
        VncClient.rgbaToArgb(byteArrayOf(0x11, 0x22, 0x33, 0, -1, 0, 0, 0), out, 2)
        assertArrayEquals(intArrayOf(0xFF112233.toInt(), 0xFFFF0000.toInt()), out)
    }

    @Test
    fun `keys map to X11 symbols`() {
        assertEquals('a'.code, VncClient.keysym(KeyEvent.KEYCODE_A, 'a'.code))
        assertEquals('ß'.code, VncClient.keysym(0, 'ß'.code))
        assertEquals(0x010020AC, VncClient.keysym(0, '€'.code))
        assertEquals(0xFF0D, VncClient.keysym(KeyEvent.KEYCODE_ENTER, 10))
        assertEquals(0xFFC9, VncClient.keysym(KeyEvent.KEYCODE_F12, 0))
        assertNull(VncClient.keysym(KeyEvent.KEYCODE_VOLUME_UP, 0))
    }
}
