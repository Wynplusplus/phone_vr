package org.novavr.app.pi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater

class PiTest {
    private fun message(w: Int, h: Int, tiles: Map<Int, Byte>): ByteArray {
        val raw = ByteBuffer.allocate(tiles.size * (2 + 15360)).order(ByteOrder.LITTLE_ENDIAN)
        tiles.keys.forEach { raw.putShort(it.toShort()) }
        tiles.values.forEach { v -> repeat(15360) { raw.put(v) } }
        val z = ByteArray(raw.capacity() + 100)
        val n = Deflater(1).run { setInput(raw.array()); finish(); deflate(z) }
        return ByteArrayOutputStream().apply {
            write(ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).putInt(0x31534246).putInt(w).putInt(h).putInt(tiles.size).putInt(n).array())
            write(z, 0, n)
        }.toByteArray()
    }

    private fun stream(vararg messages: ByteArray) = DataInputStream(messages.reduce { a, b -> a + b }.inputStream())

    @Test
    fun `changed tiles land in the right place, cut at the edges`() {
        val p = PiPicture()
        val s = stream(message(100, 70, mapOf(0 to 1, 1 to 2, 2 to 3, 3 to 4)), message(100, 70, emptyMap()), message(100, 70, mapOf(3 to 9)))
        assertTrue(p.read(s))
        fun at(x: Int, y: Int) = p.pixels[(y * 100 + x) * 4].toInt()
        assertEquals(listOf(1, 2, 3, 4), listOf(at(63, 59), at(64, 0), at(0, 60), at(99, 69)))
        assertFalse(p.read(s))
        assertTrue(p.read(s))
        assertEquals(listOf(1, 2, 3, 9), listOf(at(0, 0), at(99, 59), at(63, 69), at(64, 60)))
    }

    @Test
    fun `bad data is refused`() {
        assertThrows(IOException::class.java) { PiPicture().read(stream(ByteArray(20))) }
        assertThrows(IOException::class.java) { PiPicture().read(stream(message(64, 60, mapOf(5 to 1)))) }
    }

    @Test
    fun `search covers the phone's own network only`() {
        val hosts = PiConnection.hostsIn(byteArrayOf(192.toByte(), 168.toByte(), 127, 70), 24)
        assertEquals(253, hosts.size)
        assertTrue("192.168.50.96" in hosts && "192.168.50.70" !in hosts && "192.168.50.255" !in hosts)
        assertEquals(listOf("10.0.0.5"), PiConnection.hostsIn(byteArrayOf(10, 0, 0, 6), 30))
    }
}
