/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.media

import android.Manifest
import android.app.Activity
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size

/** A video or song on the phone. */
class LocalMedia(val url: String, val title: String, val subtitle: String, val seconds: Long, val isAudio: Boolean)

/** What Android's media index knows, including SD cards. */
class MediaLibrary(context: Context) {
    private val app = context.applicationContext

    fun allowed(audio: Boolean): Boolean {
        fun has(p: String) = app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT < 33 -> has(Manifest.permission.READ_EXTERNAL_STORAGE)
            audio -> has(Manifest.permission.READ_MEDIA_AUDIO)
            // Android 14 and later can also share only some videos.
            else -> has(Manifest.permission.READ_MEDIA_VIDEO) ||
                Build.VERSION.SDK_INT >= 34 && has(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }
    }

    /** Newest videos first; songs by artist and album. Slow. */
    fun list(audio: Boolean): List<LocalMedia> {
        if (!allowed(audio)) return emptyList()
        val table = if (audio) MediaStore.Audio.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val name = if (audio) MediaStore.Audio.Media.TITLE else MediaStore.Video.Media.DISPLAY_NAME
        val group = if (audio) MediaStore.Audio.Media.ARTIST else MediaStore.Video.Media.BUCKET_DISPLAY_NAME
        val order = if (audio) "artist, album, track, title" else "date_added DESC"
        val out = ArrayList<LocalMedia>()
        app.contentResolver.query(
            table, arrayOf("_id", name, group, "duration"), if (audio) "is_music != 0" else null, null, order,
        )?.use { c ->
            while (c.moveToNext()) {
                val title = c.getString(1) ?: continue
                out += LocalMedia(
                    ContentUris.withAppendedId(table, c.getLong(0)).toString(),
                    if (audio) title else title.substringBeforeLast('.'),
                    c.getString(2)?.takeIf { it != MediaStore.UNKNOWN_STRING }.orEmpty(),
                    c.getLong(3) / 1000,
                    audio,
                )
            }
        }
        return out
    }

    fun thumbnail(media: LocalMedia): Bitmap? =
        runCatching { app.contentResolver.loadThumbnail(Uri.parse(media.url), Size(256, 144), null) }.getOrNull()

    companion object {
        val permissions = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

        /** Asks on the phone's screen. */
        fun ask(activity: Activity) = activity.requestPermissions(permissions, 1)
    }
}
