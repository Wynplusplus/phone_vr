/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.terminal

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Termux's official base system inside ShineView's own folder (tools/fetch-terminal.sh).
 *
 * Its programs only work in /data/data/com.termux, and Android does not let apps
 * run files they have written. proot solves both: it shows our folder under that
 * path, and starts programs through its loader, which is installed with the app.
 */
class TermuxSystem(private val context: Context) {
    private val libraries = File(context.applicationInfo.nativeLibraryDir)
    private val root = File(context.filesDir, "termux")
    private val prefix = File(root, "files/usr")
    private val home = File(root, "files/home")

    val isInstalled get() = prefix.isDirectory

    /** Unpacks the system. Slow: not on the main thread. */
    fun install(onProgress: (Int) -> Unit) {
        if (isInstalled) return
        if (context.filesDir.usableSpace < NEEDED_BYTES) throw IOException("The phone needs at least 500 MB of free storage.")
        val staging = File(root, "files/usr-staging")
        staging.deleteRecursively()
        home.mkdirs()
        File(root, "cache/apt/archives/partial").mkdirs() // Termux's app creates these for its package manager.
        ZipFile(File(libraries, "libtermux-bootstrap.so")).use { zip ->
            val count = zip.size()
            zip.entries().asSequence().forEachIndexed { i, entry ->
                val file = File(staging, entry.name)
                when {
                    entry.name == "SYMLINKS.txt" -> Unit
                    entry.isDirectory -> file.mkdirs()
                    else -> {
                        file.parentFile?.mkdirs()
                        zip.getInputStream(entry).use { from -> file.outputStream().use { from.copyTo(it, 1 shl 16) } }
                        if (EXECUTABLE.any(entry.name::startsWith)) Os.chmod(file.path, 448) // rwx------
                    }
                }
                onProgress(i * 90 / count)
            }
            val links = zip.getEntry("SYMLINKS.txt") ?: throw IOException("The base system is incomplete.")
            zip.getInputStream(links).bufferedReader().forEachLine { line ->
                val (target, path) = symlink(line) ?: return@forEachLine
                val link = File(staging, path)
                link.parentFile?.mkdirs()
                try {
                    Os.symlink(target, link.path)
                } catch (e: ErrnoException) {
                    throw IOException("Cannot create $path", e)
                }
            }
        }
        File(staging, "tmp").mkdirs()
        if (!staging.renameTo(prefix)) throw IOException("Cannot finish the setup.")
        try {
            configure()
        } catch (e: IOException) {
            prefix.renameTo(staging) // Not installed: the next try starts afresh.
            throw e
        }
        onProgress(100)
    }

    /** What the packages do after being unpacked, such as setting up certificates. */
    private fun configure() {
        val log = File(context.cacheDir, "terminal-setup.log")
        val process = ProcessBuilder(command("$PREFIX/bin/bash", "$PREFIX/$SECOND_STAGE").toList())
            .redirectErrorStream(true).redirectOutput(log).directory(home)
            .also { builder ->
                builder.environment().clear()
                environment().forEach { builder.environment()[it.substringBefore('=')] = it.substringAfter('=') }
            }
            .start()
        process.outputStream.close()
        if (!process.waitFor(3, TimeUnit.MINUTES)) {
            process.destroyForcibly()
            throw IOException("The setup took too long.")
        }
        if (process.exitValue() != 0) {
            throw IOException("The setup failed: ${log.readLines().lastOrNull { it.isNotBlank() }.orEmpty().take(200)}")
        }
        runCatching { Os.symlink("/sdcard/Download", File(home, "downloads").path) }
    }

    fun loginCommand() = command("$PREFIX/bin/login")

    val proot get() = File(libraries, "libproot.so").path
    val directory: String get() = home.path

    private fun command(vararg program: String) = arrayOf(
        proot, "--kill-on-exit", "-b", "${root.path}:$TERMUX", "-w", "$TERMUX/files/home",
        // Only proot itself needs our libraries.
        "$PREFIX/bin/env", "-u", "LD_LIBRARY_PATH", "-u", "PROOT_LOADER", "-u", "PROOT_TMP_DIR", *program,
    )

    fun environment(): Array<String> {
        val android = System.getenv().filterKeys { it in PASSED_ON }.map { "${it.key}=${it.value}" }
        return (
            android + listOf(
                "LD_LIBRARY_PATH=${libraries.path}",
                "PROOT_LOADER=${File(libraries, "libproot-loader.so").path}",
                "PROOT_TMP_DIR=${context.cacheDir.path}",
                "HOME=$TERMUX/files/home",
                "PREFIX=$PREFIX",
                "PATH=$PREFIX/bin",
                "TMPDIR=$PREFIX/tmp",
                "LANG=en_US.UTF-8",
                "TERM=xterm-256color",
                "COLORTERM=truecolor",
                "TERMUX_VERSION=0.118.3",
                // proot already starts the programs.
                "TERMUX_EXEC__SYSTEM_LINKER_EXEC__MODE=disable",
            )
            ).toTypedArray()
    }

    companion object {
        private const val TERMUX = "/data/data/com.termux"
        private const val PREFIX = "$TERMUX/files/usr"
        private const val SECOND_STAGE = "etc/termux/termux-bootstrap/second-stage/termux-bootstrap-second-stage.sh"
        private const val NEEDED_BYTES = 500L shl 20
        private val EXECUTABLE = listOf("bin/", "libexec/", "lib/apt/apt-helper", "lib/apt/methods/", "etc/termux/termux-bootstrap/")
        private val PASSED_ON = setOf(
            "ANDROID_ART_ROOT", "ANDROID_ASSETS", "ANDROID_DATA", "ANDROID_I18N_ROOT", "ANDROID_ROOT", "ANDROID_STORAGE",
            "ANDROID_TZDATA_ROOT", "BOOTCLASSPATH", "DEX2OATBOOTCLASSPATH", "EXTERNAL_STORAGE", "SYSTEMSERVERCLASSPATH",
        )

        /** "target←./link", as in SYMLINKS.txt. */
        internal fun symlink(line: String): Pair<String, String>? {
            val parts = line.split('←')
            return if (parts.size == 2) parts[0] to parts[1].removePrefix("./") else null
        }
    }
}
