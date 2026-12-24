/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.fedora

import android.graphics.Bitmap
import android.util.Log
import android.view.KeyEvent
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Minimal VNC (RFB 3.8) viewer for the desktop running on this phone. Raw
 * pixels: compressing them would only cost time over the loopback interface.
 * Callbacks arrive on a worker thread.
 */
class VncClient(private val port: Int, private val password: String, private val listener: Listener) {
    interface Listener {
        /** The picture in [bitmap] changed; hold its monitor while drawing. */
        fun onFrame(bitmap: Bitmap)
        fun onClosed(reason: Reason)
    }

    enum class Reason { NOT_RUNNING, WRONG_PASSWORD, ENDED }

    private class WrongPassword : IOException()

    @Volatile
    private var closed = false
    private val socket = Socket()
    private var out: DataOutputStream? = null
    private val sender = Executors.newSingleThreadExecutor()

    fun start() {
        thread(name = "ShineView-Vnc") {
            val reason = try {
                run()
                Reason.ENDED
            } catch (_: ConnectException) {
                Reason.NOT_RUNNING
            } catch (_: WrongPassword) {
                Reason.WRONG_PASSWORD
            } catch (e: IOException) {
                if (!closed) Log.w(TAG, "Desktop connection ended", e)
                Reason.ENDED
            }
            val wasClosed = closed
            close()
            if (!wasClosed) listener.onClosed(reason)
        }
    }

    fun close() {
        closed = true
        sender.shutdown()
        thread { runCatching { socket.close() } }
    }

    /** @param buttons bit 0 left, 1 middle, 2 right, 3 wheel up, 4 wheel down. */
    fun pointer(x: Int, y: Int, buttons: Int) = send {
        writeByte(5); writeByte(buttons); writeShort(x); writeShort(y)
    }

    fun key(keysym: Int, down: Boolean) = send {
        writeByte(4); writeByte(if (down) 1 else 0); writeShort(0); writeInt(keysym)
    }

    private fun send(message: DataOutputStream.() -> Unit) {
        try {
            sender.execute {
                val o = out ?: return@execute
                runCatching { synchronized(o) { o.message(); o.flush() } }
            }
        } catch (_: RejectedExecutionException) {
            // closed meanwhile
        }
    }

    private fun run() {
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 3000)
        socket.soTimeout = 15_000
        val input = DataInputStream(socket.getInputStream().buffered(1 shl 18))
        val o = DataOutputStream(socket.getOutputStream().buffered())
        val version = ByteArray(12).also(input::readFully)
        if (!String(version).startsWith("RFB ")) throw IOException("Not a VNC server")
        o.write("RFB 003.008\n".toByteArray()); o.flush()
        val types = ByteArray(input.readUnsignedByte()).also(input::readFully)
        // No choice at all: locked out for a while after wrong passwords.
        if (types.isEmpty()) throw WrongPassword()
        // Never go without a password: another app could sit on this port.
        if (VNC_AUTH !in types) throw IOException("The desktop does not ask for a password")
        o.writeByte(VNC_AUTH.toInt()); o.flush()
        val challenge = ByteArray(16).also(input::readFully)
        o.write(answer(password, challenge)); o.flush()
        if (input.readInt() != 0) throw WrongPassword()
        o.writeByte(1); o.flush() // share with other viewers
        val width = input.readUnsignedShort()
        val height = input.readUnsignedShort()
        if (width !in 1..4096 || height !in 1..4096) throw IOException("Bad desktop size")
        input.skipFully(16)
        input.skipFully(input.readInt())
        synchronized(o) {
            // 32 bit, red in the first byte: the layout of an ARGB_8888 bitmap.
            o.write(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, -1, 0, -1, 0, -1, 0, 8, 16, 0, 0, 0))
            // Raw, CopyRect, and "cursor": ShineView draws the pointer itself.
            o.writeByte(2); o.writeByte(0); o.writeShort(3)
            o.writeInt(RAW); o.writeInt(COPY); o.writeInt(CURSOR)
            request(o, width, height, incremental = false)
        }
        out = o
        socket.soTimeout = 0 // an idle desktop sends nothing
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(width * height)
        while (!closed) {
            when (val type = input.readUnsignedByte()) {
                0 -> {
                    input.skipFully(1)
                    repeat(input.readUnsignedShort()) { readRectangle(input, bitmap, pixels) }
                    listener.onFrame(bitmap)
                    synchronized(o) { request(o, width, height, incremental = true) }
                }
                1 -> { input.skipFully(3); input.skipFully(input.readUnsignedShort() * 6) }
                2 -> Unit // bell
                3 -> { input.skipFully(3); input.skipFully(input.readInt()) } // clipboard
                else -> throw IOException("Unknown message $type")
            }
        }
    }

    private fun request(o: DataOutputStream, width: Int, height: Int, incremental: Boolean) {
        o.writeByte(3); o.writeByte(if (incremental) 1 else 0)
        o.writeShort(0); o.writeShort(0); o.writeShort(width); o.writeShort(height)
        o.flush()
    }

    private fun readRectangle(input: DataInputStream, bitmap: Bitmap, pixels: IntArray) {
        val x = input.readUnsignedShort()
        val y = input.readUnsignedShort()
        val w = input.readUnsignedShort()
        val h = input.readUnsignedShort()
        val encoding = input.readInt()
        if (encoding == CURSOR) {
            input.skipFully(w * h * 4 + (w + 7) / 8 * h)
            return
        }
        if (x + w > bitmap.width || y + h > bitmap.height) throw IOException("Bad rectangle")
        if (w == 0 || h == 0) return
        when (encoding) {
            RAW -> {
                val bytes = ByteArray(w * h * 4).also(input::readFully)
                rgbaToArgb(bytes, pixels, w * h)
                synchronized(bitmap) { bitmap.setPixels(pixels, 0, w, x, y, w, h) }
            }
            COPY -> {
                val fromX = input.readUnsignedShort()
                val fromY = input.readUnsignedShort()
                if (fromX + w > bitmap.width || fromY + h > bitmap.height) throw IOException("Bad rectangle")
                synchronized(bitmap) {
                    bitmap.getPixels(pixels, 0, w, fromX, fromY, w, h)
                    bitmap.setPixels(pixels, 0, w, x, y, w, h)
                }
            }
            else -> throw IOException("Unknown encoding $encoding")
        }
    }

    private fun DataInputStream.skipFully(count: Int) {
        if (count !in 0..MAX_SKIP) throw IOException("Bad length")
        var left = count
        while (left > 0) {
            val n = skipBytes(left)
            if (n > 0) left -= n else { readByte(); left-- }
        }
    }

    companion object {
        private const val TAG = "ShineView-Fedora"
        private const val VNC_AUTH: Byte = 2
        private const val RAW = 0
        private const val COPY = 1
        private const val CURSOR = -239
        private const val MAX_SKIP = 16 * 1024 * 1024

        internal fun rgbaToArgb(bytes: ByteArray, pixels: IntArray, count: Int) {
            val words = ByteBuffer.wrap(bytes).asIntBuffer() // big endian: RRGGBBxx
            for (i in 0 until count) pixels[i] = (words.get(i) ushr 8) or (0xFF shl 24)
        }

        /** VNC's DES challenge response; its key bytes have their bits reversed. */
        internal fun answer(password: String, challenge: ByteArray): ByteArray {
            val key = ByteArray(8)
            password.toByteArray().take(8).forEachIndexed { i, b ->
                key[i] = (Integer.reverse(b.toInt()) ushr 24).toByte()
            }
            @android.annotation.SuppressLint("GetInstance") // fixed by the protocol; loopback only
            val des = Cipher.getInstance("DES/ECB/NoPadding")
            des.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "DES"))
            return des.doFinal(challenge)
        }

        /** X11 key symbol of an Android key, or null for keys a desktop does not know. */
        fun keysym(keyCode: Int, unicode: Int): Int? = SPECIAL[keyCode] ?: when (unicode) {
            in 0x20..0x7E, in 0xA0..0xFF -> unicode
            in 0x100..0x10FFFF -> 0x01000000 or unicode
            else -> null
        }

        private val SPECIAL: Map<Int, Int> = mapOf(
            KeyEvent.KEYCODE_DEL to 0xFF08, KeyEvent.KEYCODE_TAB to 0xFF09,
            KeyEvent.KEYCODE_ENTER to 0xFF0D, KeyEvent.KEYCODE_NUMPAD_ENTER to 0xFF8D,
            KeyEvent.KEYCODE_ESCAPE to 0xFF1B, KeyEvent.KEYCODE_FORWARD_DEL to 0xFFFF,
            KeyEvent.KEYCODE_INSERT to 0xFF63, KeyEvent.KEYCODE_MOVE_HOME to 0xFF50,
            KeyEvent.KEYCODE_MOVE_END to 0xFF57, KeyEvent.KEYCODE_PAGE_UP to 0xFF55,
            KeyEvent.KEYCODE_PAGE_DOWN to 0xFF56, KeyEvent.KEYCODE_DPAD_LEFT to 0xFF51,
            KeyEvent.KEYCODE_DPAD_UP to 0xFF52, KeyEvent.KEYCODE_DPAD_RIGHT to 0xFF53,
            KeyEvent.KEYCODE_DPAD_DOWN to 0xFF54, KeyEvent.KEYCODE_SHIFT_LEFT to 0xFFE1,
            KeyEvent.KEYCODE_SHIFT_RIGHT to 0xFFE2, KeyEvent.KEYCODE_CTRL_LEFT to 0xFFE3,
            KeyEvent.KEYCODE_CTRL_RIGHT to 0xFFE4, KeyEvent.KEYCODE_ALT_LEFT to 0xFFE9,
            KeyEvent.KEYCODE_ALT_RIGHT to 0xFE03, KeyEvent.KEYCODE_META_LEFT to 0xFFEB,
            KeyEvent.KEYCODE_META_RIGHT to 0xFFEC, KeyEvent.KEYCODE_CAPS_LOCK to 0xFFE5,
        ) + (0..11).associate { KeyEvent.KEYCODE_F1 + it to 0xFFBE + it }
    }
}
