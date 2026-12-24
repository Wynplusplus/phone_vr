/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.terminal

import android.content.ClipDescription
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Base64
import android.util.Log
import androidx.core.content.edit
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * A shell that runs in Termux, shown by ShineView. Android keeps the two apps
 * apart, so a small script in Termux (assets/termux-connect.sh) connects to
 * this phone-only port. Both ends prove that they know the same random key.
 *
 * The shell outlives the page, so programs keep running behind a video or
 * game. Main thread only, except where noted.
 */
object TermuxShell {
    const val COLUMNS = 80
    const val ROWS = 24
    private const val PORT = 5917
    private const val TAG = "ShineView-Terminal"

    private val main = Handler(Looper.getMainLooper())
    private val random = SecureRandom()
    private val writer = Executors.newSingleThreadExecutor()
    private var started = false

    @Volatile private var socket: Socket? = null

    /** The screen, or null while no shell is connected. */
    var terminal: TerminalEmulator? = null
        private set

    var onChange: () -> Unit = {}

    private val output = object : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) = send(data.copyOfRange(offset, offset + count))
        override fun titleChanged(oldTitle: String?, newTitle: String?) = Unit
        override fun onCopyTextToClipboard(text: String?) = Unit
        override fun onPasteTextFromClipboard() = Unit
        override fun onBell() = Unit
        override fun onColorsChanged() = onChange()
    }

    fun send(text: String) = send(text.toByteArray())

    private fun send(bytes: ByteArray) {
        val to = socket ?: return
        writer.execute {
            try {
                to.getOutputStream().write(bytes)
            } catch (e: IOException) {
                Log.i(TAG, "The shell is gone: ${e.message}")
            }
        }
    }

    /** Starts waiting for the script in Termux. */
    fun listen(context: Context) {
        if (started) return
        started = true
        val key = key(context)
        thread(name = "ShineView-Terminal", isDaemon = true) {
            try {
                ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1")).use { server ->
                    while (true) server.accept().use { serve(it, key) }
                }
            } catch (e: IOException) {
                Log.w(TAG, "Cannot listen", e)
                main.post { started = false }
            }
        }
    }

    /** Listener thread: one shell at a time. */
    private fun serve(client: Socket, key: String) {
        try {
            client.soTimeout = 5_000
            client.tcpNoDelay = true
            val input = client.getInputStream()
            val nonce = readLine(input)
            val challenge = hex(ByteArray(16).also(random::nextBytes))
            client.getOutputStream().write("${proof(key, "server", nonce)} $challenge\n".toByteArray())
            if (!MessageDigest.isEqual(readLine(input).toByteArray(), proof(key, "client", challenge).toByteArray())) {
                Log.w(TAG, "Refused a connection with the wrong key")
                return
            }
            client.soTimeout = 0
            socket = client
            main.post {
                terminal = TerminalEmulator(output, COLUMNS, ROWS, 16, 27, SCROLLBACK, null)
                onChange()
            }
            val buffer = ByteArray(8192)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                val bytes = buffer.copyOf(n)
                main.post { terminal?.append(bytes, n); onChange() }
            }
        } catch (e: IOException) {
            Log.i(TAG, "Connection ended: ${e.message}")
        } finally {
            if (socket === client) {
                socket = null
                main.post { terminal = null; onChange() }
            }
        }
    }

    private fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (line.length < 200) {
            val c = input.read()
            if (c < 0) throw IOException("closed early")
            if (c == '\n'.code) return line.toString()
            line.append(c.toChar())
        }
        throw IOException("not ShineView's script")
    }

    internal fun proof(key: String, side: String, nonce: String) =
        hex(MessageDigest.getInstance("SHA-256").digest("$key $side $nonce".toByteArray()))

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun key(context: Context): String {
        val prefs = context.getSharedPreferences("terminal", Context.MODE_PRIVATE)
        return prefs.getString("key", null)
            ?: hex(ByteArray(16).also(random::nextBytes)).also { prefs.edit { putString("key", it) } }
    }

    /** What to run in Termux. The script travels along, so it always matches this app. */
    fun command(context: Context): String {
        val script = context.assets.open("termux-connect.sh").use { it.readBytes() }
        val text = Base64.encodeToString(script, Base64.NO_WRAP)
        return "echo $text | base64 -d > ~/.shineview-connect; clear; bash ~/.shineview-connect $PORT ${key(context)}"
    }

    /** For the phone's clipboard, without a preview of the key. */
    fun clip(context: Context): android.content.ClipData =
        android.content.ClipData.newPlainText("ShineView", command(context)).apply {
            description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }

    private const val SCROLLBACK = 2000
}
