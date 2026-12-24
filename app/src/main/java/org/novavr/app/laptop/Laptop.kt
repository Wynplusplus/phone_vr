/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.laptop

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import androidx.core.content.edit
import org.json.JSONObject
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

data class Laptop(val id: String, val name: String, val host: String, val port: Int)

/** Finds computers running `shineview-laptop` on the same network. */
class LaptopDiscovery(
    /** Address typed in by the user, for networks that block broadcasts. */
    private val manualHost: String?,
    private val onFound: (Laptop) -> Unit,
) {
    @Volatile
    private var socket: DatagramSocket? = null

    fun start() {
        if (socket != null) return
        val s = try {
            DatagramSocket().apply { broadcast = true; soTimeout = 1000 }
        } catch (e: IOException) {
            Log.w(TAG, "Discovery unavailable", e)
            return
        }
        socket = s
        thread(name = "ShineView-Discovery", isDaemon = true) {
            val buffer = ByteArray(1024)
            while (!s.isClosed) {
                val manual = manualHost?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
                for (address in broadcastAddresses() + listOfNotNull(manual)) {
                    runCatching { s.send(DatagramPacket(QUERY, QUERY.size, address, PORT)) }
                }
                try {
                    val until = System.nanoTime() + 1_000_000_000L
                    while (System.nanoTime() < until) {
                        val packet = DatagramPacket(buffer, buffer.size)
                        s.receive(packet)
                        runCatching {
                            val j = JSONObject(String(packet.data, 0, packet.length))
                            Laptop(
                                j.getString("id").take(64), j.getString("name").take(40),
                                checkNotNull(packet.address.hostAddress), j.getInt("port"),
                            )
                        }.onSuccess(onFound)
                    }
                } catch (_: SocketTimeoutException) {
                    // ask again
                } catch (_: IOException) {
                    if (!s.isClosed) Thread.sleep(500)
                }
            }
        }
    }

    fun stop() {
        socket?.close()
        socket = null
    }

    private fun broadcastAddresses(): Set<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.toSet()
    }.getOrDefault(emptySet()) + InetAddress.getByName("255.255.255.255")

    companion object {
        const val PORT = 47855
        private val QUERY = "SHINEVIEW?".toByteArray()
        private const val TAG = "ShineView-Laptop"
    }
}

/** Remembers each paired laptop's access token and certificate. */
class LaptopPairings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("laptops", Context.MODE_PRIVATE)
    var manualHost: String?
        get() = prefs.getString("manual_host", null)
        set(value) = prefs.edit { putString("manual_host", value) }

    fun token(id: String): String? = prefs.getString("$id.token", null)
    fun fingerprint(id: String): String? = prefs.getString("$id.cert", null)
    fun save(id: String, token: String, fingerprint: String) = prefs.edit {
        putString("$id.token", token)
        putString("$id.cert", fingerprint)
    }

    fun forget(id: String) = prefs.edit { remove("$id.token"); remove("$id.cert") }
}

/**
 * Receives one laptop's screen: TLS connection, hardware H.264 decoding
 * straight to [surface], PCM audio. Callbacks arrive on worker threads.
 */
class LaptopStream(
    private val laptop: Laptop,
    private val pairings: LaptopPairings,
    /** Six digits shown on the laptop, or null when already paired. */
    private val code: String?,
    private val surface: Surface,
    private val listener: Listener,
) {
    interface Listener {
        fun onStarted(width: Int, height: Int)
        /** @param needsCode the laptop does not know this phone (any more). */
        fun onStopped(message: String, needsCode: Boolean)
    }

    @Volatile
    private var closed = false

    @Volatile
    private var socket: SSLSocket? = null
    private val audio = ArrayBlockingQueue<ByteArray>(12)

    private class Refused(message: String, val needsCode: Boolean) : IOException(message)

    private val worker = thread(start = false, name = "ShineView-Laptop") {
        var message = "The laptop ended the connection."
        var needsCode = false
        try {
            run()
        } catch (e: Refused) {
            message = checkNotNull(e.message); needsCode = e.needsCode
        } catch (e: Exception) {
            Log.w(TAG, "Laptop stream ended", e)
            if (e !is java.io.EOFException) message = "Connection lost: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            runCatching { socket?.close() }
        }
        if (!closed) listener.onStopped(message, needsCode)
    }

    fun start() = worker.start()

    /** Stops and waits briefly, so the surface is free for the next user. */
    fun close() {
        closed = true
        thread { runCatching { socket?.close() } } // never on the main thread
        worker.join(1500)
    }

    private fun run() {
        var fingerprint = ""
        val trust = @android.annotation.SuppressLint("CustomX509TrustManager") object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw java.security.cert.CertificateException()

            // The laptop's certificate is self-signed: pinned when pairing, compared ever after.
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                fingerprint = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
                val known = pairings.fingerprint(laptop.id)
                if (code == null && known != null && known != fingerprint) {
                    throw java.security.cert.CertificateException("unknown laptop identity")
                }
            }

            override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
        }
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        val s = tls.socketFactory.createSocket() as SSLSocket
        socket = s
        if (closed) return
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(laptop.host, laptop.port), 5000)
        s.soTimeout = 10_000
        s.startHandshake()

        val hello = JSONObject().put("name", Build.MODEL)
        if (code != null) hello.put("code", code) else hello.put("token", pairings.token(laptop.id).orEmpty())
        s.outputStream.write((hello.toString() + "\n").toByteArray())
        s.outputStream.flush()
        s.soTimeout = 90_000 // the laptop may be asking which screen to share

        val input = DataInputStream(s.inputStream.buffered(1 shl 16))
        val reply = JSONObject(readLine(input))
        reply.optString("token").takeIf { it.isNotEmpty() }?.let { pairings.save(laptop.id, it, fingerprint) }
        if (!reply.optBoolean("ok")) {
            throw Refused(reply.optString("error", "The laptop refused the connection."), reply.optBoolean("needsCode"))
        }
        s.soTimeout = 10_000
        receive(input, reply.getInt("width"), reply.getInt("height"))
    }

    private fun receive(input: DataInputStream, width: Int, height: Int) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_FRAME)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var decoding = true
        var output: Thread? = null
        val speaker = thread(name = "ShineView-Audio") { playAudio() }
        try {
            codec.configure(format, surface, null, 0)
            codec.start()
            output = thread(name = "ShineView-Decoder") {
                val info = MediaCodec.BufferInfo()
                try {
                    while (decoding) {
                        val i = codec.dequeueOutputBuffer(info, 20_000)
                        if (i >= 0) codec.releaseOutputBuffer(i, true) // show at once: lowest delay
                    }
                } catch (_: IllegalStateException) {
                    // codec stopped or failed; the input side reports it
                }
            }
            listener.onStarted(width, height)
            var haveKeyFrame = false
            while (!closed) {
                val type = input.readUnsignedByte()
                val size = input.readInt()
                if (size !in 0..MAX_FRAME) throw IOException("Bad data from the laptop")
                val data = ByteArray(size).also(input::readFully)
                when (type) {
                    KEY_FRAME, DELTA_FRAME -> {
                        haveKeyFrame = haveKeyFrame || type == KEY_FRAME
                        if (haveKeyFrame) decode(codec, data)
                    }
                    AUDIO -> if (!audio.offer(data)) {
                        audio.poll() // fell behind: drop the oldest rather than add delay
                        audio.offer(data)
                    }
                }
            }
        } finally {
            decoding = false
            output?.join(500)
            speaker.interrupt()
            runCatching { codec.stop() }
            codec.release()
        }
    }

    private fun decode(codec: MediaCodec, data: ByteArray) {
        while (!closed) {
            val i = codec.dequeueInputBuffer(50_000)
            if (i < 0) continue
            checkNotNull(codec.getInputBuffer(i)).put(data)
            codec.queueInputBuffer(i, 0, data.size, System.nanoTime() / 1000, 0)
            return
        }
    }

    private fun playAudio() {
        val format = AudioFormat.Builder().setSampleRate(48_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
        val minimum = AudioTrack.getMinBufferSize(48_000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
            )
            .setAudioFormat(format)
            .setBufferSizeInBytes(minimum * 2)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        try {
            track.play()
            while (!closed && !Thread.interrupted()) {
                val data = audio.poll(500, TimeUnit.MILLISECONDS) ?: continue
                track.write(data, 0, data.size)
            }
        } catch (_: InterruptedException) {
            // stream ended
        } finally {
            track.release()
        }
    }

    private fun readLine(input: DataInputStream): String {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.readUnsignedByte()
            if (b == '\n'.code) return out.toString("UTF-8")
            out.write(b)
            if (out.size() > 4096) throw IOException("Bad reply from the laptop")
        }
    }

    private companion object {
        const val TAG = "ShineView-Laptop"
        const val KEY_FRAME = 1
        const val DELTA_FRAME = 2
        const val AUDIO = 3
        const val MAX_FRAME = 4 * 1024 * 1024
    }
}
