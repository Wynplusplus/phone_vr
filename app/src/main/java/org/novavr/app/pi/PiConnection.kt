/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.pi

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import com.jcraft.jsch.Session
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The Raspberry Pi set up with tools/pair-pi.sh. That script leaves `pi.json` (address, user and the
 * Pi's public SSH key) in the app's own folder and allows this phone's key to do one thing on the Pi:
 * send its screen.
 */
class PiPairing(private val context: Context) {
    data class Pi(val name: String, val user: String, val host: String, val hostKey: String)

    private val prefs = context.applicationContext.getSharedPreferences("pi", Context.MODE_PRIVATE)
    private val keyFile = File(context.filesDir, "pi_key")

    val pi: Pi?
        get() = runCatching {
            val j = JSONObject(File(context.getExternalFilesDir(null), "pi.json").readText())
            Pi(j.optString("name", "Raspberry Pi").take(40), j.getString("user"), j.getString("host"), j.getString("hostKey"))
        }.getOrNull()

    var lastAddress: String?
        get() = prefs.getString("address", null)
        set(value) = prefs.edit { putString("address", value) }

    /** Creates the phone's key on first use and leaves its public half where the pairing script can read it. */
    @Synchronized
    fun privateKey(): ByteArray {
        val public = File(context.getExternalFilesDir(null), "pi_key.pub")
        if (!keyFile.exists() || !public.exists()) {
            val pair = KeyPair.genKeyPair(JSch(), KeyPair.ECDSA, 256)
            keyFile.outputStream().use { pair.writePrivateKey(it) }
            public.outputStream().use { pair.writePublicKey(it, "ShineView") }
            pair.dispose()
        }
        return keyFile.readBytes()
    }
}

/** An SSH session to the paired Pi. Its identity is its key, so its address may change. */
class PiConnection private constructor(private val session: Session, private val channel: ChannelExec, val input: DataInputStream) {
    fun close() {
        runCatching { channel.disconnect() }
        runCatching { session.disconnect() }
    }

    companion object {
        private const val TAG = "ShineView-Pi"

        /** Blocks. Looks at the last address, the Pi's name and then every device on the phone's Wi-Fi or hotspot. */
        fun open(pairing: PiPairing): PiConnection {
            val pi = pairing.pi ?: throw IOException("No Raspberry Pi is set up yet.")
            val key = pairing.privateKey()
            for (name in listOfNotNull(pairing.lastAddress, pi.host, "malum.local").distinct()) {
                val address = runCatching { InetAddress.getByName(name).hostAddress }.getOrNull() ?: continue
                if (answers(address, 1500)) connect(pi, key, address)?.let { pairing.lastAddress = address; return it }
            }
            for (address in neighbours()) connect(pi, key, address)?.let { pairing.lastAddress = address; return it }
            throw IOException("The Raspberry Pi was not found.")
        }

        private fun connect(pi: PiPairing.Pi, key: ByteArray, address: String): PiConnection? {
            val jsch = JSch()
            jsch.addIdentity("ShineView", key, null, null)
            jsch.hostKeyRepository.add(HostKey(address, Base64.getDecoder().decode(pi.hostKey)), null)
            val session = jsch.getSession(pi.user, address, 22)
            session.setConfig("StrictHostKeyChecking", "yes")
            session.setConfig("server_host_key", "ecdsa-sha2-nistp256")
            session.setConfig("PreferredAuthentications", "publickey")
            session.setConfig("kex", "ecdh-sha2-nistp256")
            session.setConfig("cipher.s2c", "aes128-gcm@openssh.com,aes128-ctr")
            session.setConfig("cipher.c2s", "aes128-gcm@openssh.com,aes128-ctr")
            session.setServerAliveInterval(4000)
            session.setServerAliveCountMax(2)
            return try {
                session.connect(8000)
                val channel = session.openChannel("exec") as ChannelExec
                channel.setCommand("screen") // the Pi ignores this: the key is tied to one command
                val input = DataInputStream(channel.inputStream.buffered(1 shl 17))
                channel.connect(8000)
                PiConnection(session, channel, input)
            } catch (e: com.jcraft.jsch.JSchException) {
                Log.w(TAG, "$address: ${e.message}") // often simply another computer
                session.disconnect()
                null
            }
        }

        private fun answers(address: String, timeoutMs: Int) = runCatching {
            Socket().use { it.connect(InetSocketAddress(address, 22), timeoutMs) }
        }.isSuccess

        private fun neighbours(): List<String> {
            val all = runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
                    .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !MOBILE.containsMatchIn(it.name) }
                    .flatMap { it.interfaceAddresses }
                    .filter { it.address is Inet4Address && it.address.isSiteLocalAddress && it.networkPrefixLength >= 24 }
                    .flatMap { hostsIn(it.address.address, it.networkPrefixLength.toInt()) }.distinct()
            }.getOrDefault(emptyList())
            if (all.isEmpty()) return emptyList()
            val pool = Executors.newFixedThreadPool(48)
            return try {
                pool.invokeAll(all.map { Callable { it.takeIf { a -> answers(a, 700) } } }, 8, TimeUnit.SECONDS)
                    .mapNotNull { try { it.get() } catch (_: ExecutionException) { null } catch (_: java.util.concurrent.CancellationException) { null } }
            } finally {
                pool.shutdownNow()
            }
        }

        private val MOBILE = Regex("^(rmnet|ccmni|tun|ppp|v4-|dummy)")

        /** Every other address of a network with at most 254 devices. */
        internal fun hostsIn(own: ByteArray, prefix: Int): List<String> {
            require(prefix in 24..32)
            val last = own[3].toInt() and 0xff
            val size = 1 shl (32 - prefix)
            val first = last and (size - 1).inv()
            return (first + 1 until first + size - 1).filter { it != last }
                .map { "${own[0].toInt() and 0xff}.${own[1].toInt() and 0xff}.${own[2].toInt() and 0xff}.$it" }
        }
    }
}
