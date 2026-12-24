/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.emulator

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import androidx.core.content.edit
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.zip.ZipInputStream

/** A game file in the player's folder. */
class Rom(val uri: Uri, val fileName: String, val folderId: String, val system: GameSystem?) {
    val title = gameTitle(fileName)
    val key: String get() = uri.toString()
}

/**
 * The games in the one folder the player chose. ShineView can read that
 * folder only; emulator cores want plain files, so a game is copied into the
 * app's cache before it starts.
 */
class GameLibrary(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val resolver = app.contentResolver

    val folder: Uri?
        get() = prefs.getString("folder", null)?.let(Uri::parse)
            ?.takeIf { f -> resolver.persistedUriPermissions.any { it.uri == f && it.isReadPermission } }

    fun useFolder(tree: Uri) {
        val old = folder
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit { putString("folder", tree.toString()) }
        if (old != null && old != tree) {
            runCatching { resolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    /** Last played first, then by name. Slow. */
    fun scan(): List<Rom> {
        val tree = folder ?: return emptyList()
        val found = ArrayList<Rom>()
        walk(tree, DocumentsContract.getTreeDocumentId(tree), 0) { id, name, parent ->
            val system = GameSystem.of(name)
            if (system != null || name.endsWith(".zip", ignoreCase = true)) {
                found += Rom(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, parent, system)
            }
        }
        return found.sortedWith(compareByDescending<Rom> { prefs.getLong("played ${it.key}", 0L) }.thenBy { it.title.lowercase() })
    }

    fun played(rom: Rom) = prefs.edit { putLong("played ${rom.key}", System.currentTimeMillis()) }

    private fun walk(tree: Uri, id: String, depth: Int, onFile: (id: String, name: String, parent: String) -> Unit) {
        val folders = ArrayList<String>()
        try {
            children(tree, id) { child, name, mime ->
                if (mime == Document.MIME_TYPE_DIR) folders += child else onFile(child, name, id)
            }
        } catch (e: RuntimeException) { // e.g. the folder or SD card is gone
            Log.w(TAG, "Cannot list a folder", e)
        }
        if (depth < MAX_DEPTH) folders.forEach { walk(tree, it, depth + 1, onFile) }
    }

    private fun children(tree: Uri, id: String, each: (id: String, name: String, mime: String) -> Unit) {
        resolver.query(
            DocumentsContract.buildChildDocumentsUriUsingTree(tree, id),
            arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null,
        )?.use { c -> while (c.moveToNext()) each(c.getString(0), c.getString(1) ?: continue, c.getString(2).orEmpty()) }
    }

    /** A game as plain files, ready for a core. */
    class Prepared(val file: File, val system: GameSystem)

    /** Copies [rom] into the cache, unless it is still there. Slow for discs. */
    @Throws(IOException::class)
    fun prepare(rom: Rom): Prepared {
        val root = File(app.cacheDir, "games")
        val dir = File(root, Integer.toHexString(rom.key.hashCode()))
        val done = File(dir, ".complete")
        if (!done.exists()) {
            // Only the last game stays, so that discs do not pile up.
            root.deleteRecursively()
            if (!dir.mkdirs()) throw IOException("There is no space for the game")
            if (rom.system == null) unzip(rom, dir) else {
                val main = File(dir, safeName(rom.fileName))
                copy(rom.uri, main)
                if (main.extension.equals("cue", ignoreCase = true)) copyTracks(rom, main, dir)
            }
            done.createNewFile()
        }
        val file = dir.listFiles().orEmpty().filter { it != done && GameSystem.of(it.name) != null }.minByOrNull { it.name }
            ?: throw IOException("There is no supported game in this file")
        return Prepared(file, checkNotNull(GameSystem.of(file.name)))
    }

    private fun copyTracks(rom: Rom, cue: File, dir: File) {
        val tree = checkNotNull(folder)
        val siblings = HashMap<String, Uri>()
        children(tree, rom.folderId) { id, name, _ -> siblings[name.lowercase()] = DocumentsContract.buildDocumentUriUsingTree(tree, id) }
        for (track in cueTracks(cue.readText())) {
            val uri = siblings[track.lowercase()] ?: throw FileNotFoundException("“$track” is missing next to the .cue file")
            copy(uri, File(dir, safeName(track)))
        }
    }

    private fun unzip(rom: Rom, dir: File) {
        open(rom.uri).use { raw ->
            val zip = ZipInputStream(raw.buffered())
            var room = MAX_UNZIPPED
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = safeName(entry.name.substringAfterLast('/'))
                if (entry.isDirectory || name.isEmpty()) continue
                File(dir, name).outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        room -= n
                        if (room < 0) throw IOException("The zip file is too large")
                        out.write(buffer, 0, n)
                    }
                }
            }
        }
    }

    private fun copy(from: Uri, to: File) = open(from).use { i -> to.outputStream().use { i.copyTo(it, 1 shl 20) } }

    private fun open(uri: Uri) = resolver.openInputStream(uri) ?: throw FileNotFoundException("The file cannot be opened")

    private fun safeName(name: String) = name.replace('/', '_').trimStart('.')

    /** Battery saves and save states, kept until the app is uninstalled. */
    fun saves(rom: Rom) = Saves(File(app.filesDir, "saves").apply { mkdirs() }, "${safeName(rom.title)}-${Integer.toHexString(rom.key.hashCode())}")

    class Saves(dir: File, name: String) {
        private val memory = File(dir, "$name.srm")
        private val state = File(dir, "$name.state")
        val hasState get() = state.exists()
        fun readMemory() = memory.takeIf(File::exists)?.readBytes()
        fun writeMemory(data: ByteArray) = write(memory, data)
        fun readState() = state.takeIf(File::exists)?.readBytes()
        fun writeState(data: ByteArray) = write(state, data)

        /** Never leaves half a save behind. */
        private fun write(file: File, data: ByteArray): Boolean = try {
            val fresh = File(file.path + ".new")
            fresh.writeBytes(data)
            fresh.renameTo(file)
        } catch (e: IOException) {
            Log.w(TAG, "Cannot save", e)
            false
        }
    }

    private companion object {
        const val TAG = "ShineView-Games"
        const val MAX_DEPTH = 5
        const val MAX_UNZIPPED = 1L shl 30
    }
}
