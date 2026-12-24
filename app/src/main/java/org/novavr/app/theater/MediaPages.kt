/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.novavr.app.media.LocalMedia
import org.novavr.app.media.MediaLibrary
import org.novavr.app.pad.Pad

/** Videos and music stored on the phone. */
class MediaPage(host: TheaterHost) : ListPage(host) {
    private val library = MediaLibrary(host.activity)
    private var audio = false
    private var asked = false
    private var items: List<LocalMedia>? = null
    private val images = LruCache<String, Bitmap>(60)
    private val wanted = HashSet<String>()

    override val size get() = items?.size ?: 0

    override fun row(index: Int): Row {
        val m = checkNotNull(items)[index]
        return Row(m.title, listOf(m.subtitle, if (m.seconds > 0) clock(m.seconds * 1000) else "").filter(String::isNotEmpty).joinToString("  ·  "), images[m.url])
    }

    override fun choose(index: Int) {
        val all = items ?: return
        host.push(PlayerPage(host, all[index].url, all[index].title, all))
    }

    override fun onShow() = load()

    private fun load() {
        val forAudio = audio
        host.scope.launch {
            val found = withContext(Dispatchers.IO) { library.list(forAudio) }
            if (forAudio != audio) return@launch
            items = found
            host.invalidate()
        }
    }

    override fun draw(p: Painter) {
        p.background()
        val allowed = library.allowed(audio)
        p.frame(
            if (audio) "My media: Music" else "My media: Videos",
            (if (allowed) "A  Play" else "A  Allow") + "     L / R  ${if (audio) "Videos" else "Music"}     B  Back",
        )
        val found = items
        when {
            !allowed -> p.paragraph(
                "ShineView needs your permission to list the videos and music on this phone.\n" +
                    if (asked) "Take the phone out of the headset, press A and allow “Photos and videos” and “Music and audio” there."
                    else "Take the phone out of the headset, press A and choose Allow.",
                56f, 190f, 38f,
            )
            found == null -> p.text("Loading…", 56f, 190f, 38f, Painter.DIM)
            found.isEmpty() -> p.paragraph(
                "No ${if (audio) "music" else "videos"} found. Copy files to the phone's ${if (audio) "Music" else "Movies"} folder, for example over USB.",
                56f, 190f, 38f,
            )
            else -> { drawRows(p); if (!audio) loadImages(found) }
        }
    }

    private fun loadImages(all: List<LocalMedia>) = visibleRows.map { all[it] }.filter { wanted.add(it.url) }.forEach { m ->
        host.scope.launch {
            withContext(Dispatchers.IO) { library.thumbnail(m) }?.let { images.put(m.url, it); host.invalidate() }
        }
    }

    override fun onPad(pad: Pad): Boolean {
        when (pad) {
            Pad.L, Pad.R -> { audio = !audio; items = null; focus = 0; load() }
            Pad.CONFIRM -> if (library.allowed(audio)) return super.onPad(pad) else askForAccess()
            else -> return super.onPad(pad)
        }
        return true
    }

    private fun askForAccess() {
        // After a "no", Android stops asking and only its settings help.
        if (!asked) MediaLibrary.ask(host.activity) else host.activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${host.activity.packageName}")),
        )
        asked = true
    }
}
