/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.pi

import android.graphics.PixelFormat
import android.media.ImageWriter
import android.util.Log
import org.novavr.app.mirror.MirrorSource
import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.Inflater
import kotlin.concurrent.thread

/** The Pi's screen, kept up to date from the parts that changed (tools: fbstream). */
class PiPicture {
    var width = 0
        private set
    var height = 0
        private set
    lateinit var pixels: ByteArray
        private set
    private val header = ByteArray(20)
    private var packed = ByteArray(0)
    private var tiles = ByteArray(0)
    private val inflater = Inflater()

    /** Blocks for the next message. @return true if the picture changed. */
    fun read(input: DataInputStream): Boolean {
        input.readFully(header)
        fun int(i: Int) = (0..3).fold(0) { v, b -> v or ((header[i * 4 + b].toInt() and 0xff) shl (8 * b)) }
        val w = int(1)
        val h = int(2)
        val count = int(3)
        val size = int(4)
        if (int(0) != MAGIC || w !in 1..4096 || h !in 1..2160) throw IOException("Unknown data from the Raspberry Pi")
        val columns = (w + TILE_W - 1) / TILE_W
        val total = columns * ((h + TILE_H - 1) / TILE_H)
        val raw = count.toLong() * (2 + TILE_BYTES)
        if (count !in 0..total || size !in 0..(raw + raw / 100 + 8192).toInt()) throw IOException("Bad data from the Raspberry Pi")
        if (packed.size < size) packed = ByteArray(size)
        input.readFully(packed, 0, size)
        if (w != width || h != height) {
            width = w
            height = h
            pixels = ByteArray(w * h * 4)
        }
        if (count == 0) return false
        if (tiles.size < raw) tiles = ByteArray(raw.toInt())
        inflater.reset()
        inflater.setInput(packed, 0, size)
        var got = 0
        while (got < raw) {
            val n = inflater.inflate(tiles, got, raw.toInt() - got)
            if (n == 0) throw IOException("Incomplete picture from the Raspberry Pi")
            got += n
        }
        for (i in 0 until count) {
            val tile = (tiles[i * 2].toInt() and 0xff) or ((tiles[i * 2 + 1].toInt() and 0xff) shl 8)
            if (tile >= total) throw IOException("Bad data from the Raspberry Pi")
            val x = tile % columns * TILE_W
            val y = tile / columns * TILE_H
            val rowBytes = minOf(TILE_W, w - x) * 4
            for (row in 0 until minOf(TILE_H, h - y)) {
                System.arraycopy(tiles, count * 2 + i * TILE_BYTES + row * TILE_W * 4, pixels, ((y + row) * w + x) * 4, rowBytes)
            }
        }
        return true
    }

    fun release() = inflater.end()

    private companion object {
        const val MAGIC = 0x31534246
        const val TILE_W = 64
        const val TILE_H = 60
        const val TILE_BYTES = TILE_W * TILE_H * 4
    }
}

/** Shows the Pi on the virtual screen and connects again by itself, for example while the Pi restarts. */
class PiStream(private val pairing: PiPairing, private val target: MirrorSource, private val onState: (live: Boolean, message: String?) -> Unit) {
    @Volatile
    private var closed = false

    @Volatile
    private var connection: PiConnection? = null

    private val worker = thread(start = false, name = "ShineView-Pi") {
        while (!closed) {
            val message = try {
                val c = PiConnection.open(pairing)
                connection = c
                if (closed) break
                show(c.input)
                null
            } catch (e: Exception) {
                if (!closed) Log.w("ShineView-Pi", "Stream ended", e)
                if (e is IOException && connection == null) e.message else null
            } finally {
                connection?.close()
                connection = null
            }
            if (closed) break
            onState(false, message)
            try { Thread.sleep(2000) } catch (_: InterruptedException) { break }
        }
    }

    fun start() = worker.start()

    /** Waits briefly, so the surface is free for the next user. */
    fun close() {
        closed = true
        worker.interrupt()
        connection?.let { thread { it.close() } } // never on the main thread
        worker.join(1500)
    }

    private fun show(input: DataInputStream) {
        val picture = PiPicture()
        var writer: ImageWriter? = null
        var size = 0 to 0
        try {
            while (!closed) {
                if (!picture.read(input)) continue
                if (size != picture.width to picture.height) {
                    writer?.close()
                    size = picture.width to picture.height
                    target.setBufferSize(picture.width, picture.height)
                    writer = ImageWriter.newInstance(target.surface, 2, PixelFormat.RGBA_8888)
                    onState(true, null)
                }
                val w = checkNotNull(writer)
                val image = w.dequeueInputImage()
                val plane = image.planes[0]
                copy(picture, plane.buffer, plane.rowStride)
                w.queueInputImage(image)
            }
        } finally {
            writer?.close() // lets the video players use the surface again
            picture.release()
        }
    }

    private fun copy(picture: PiPicture, to: ByteBuffer, stride: Int) {
        val row = picture.width * 4
        if (stride == row) {
            to.put(picture.pixels, 0, row * picture.height)
        } else {
            for (y in 0 until picture.height) {
                to.position(y * stride)
                to.put(picture.pixels, y * row, row)
            }
        }
    }
}
