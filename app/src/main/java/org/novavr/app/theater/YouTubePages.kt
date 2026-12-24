/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import org.novavr.app.media.LocalMedia
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import android.view.KeyEvent
import org.novavr.app.pad.Pad
import org.novavr.app.youtube.ChunkedDataSource
import org.novavr.app.youtube.Playable
import org.novavr.app.youtube.SearchResults
import org.novavr.app.youtube.Video
import org.novavr.app.youtube.WatchHistory
import org.novavr.app.youtube.YouTube

internal fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Search results, or recently watched videos before the first search. */
class YouTubePage(host: TheaterHost) : Page(host) {
    private val history = WatchHistory(host.activity)
    private var videos: List<Video> = emptyList()
    private var results: SearchResults? = null
    private var query: String? = null
    private var focus = -1 // -1 = search field
    private var firstRow = 0
    private var message: String? = null
    private var job: Job? = null

    override fun onShow() {
        if (query == null) {
            videos = history.entries().map { it.video }
            loadThumbnails()
        }
    }

    override fun onClose() {
        job?.cancel()
    }

    override fun draw(p: Painter) {
        p.background()
        val focusSearch = focus < 0
        p.box(56f, 28f, 1168f, 76f, if (focusSearch) Painter.CARD_FOCUS else Painter.CARD)
        if (focusSearch) p.focusRing(56f, 28f, 1168f, 76f)
        p.target(56f, 28f, 1168f, 76f, hover = { focus = -1 }) { openKeyboard() }
        p.text(query ?: "Search YouTube", 88f, 80f, 40f, if (query == null) Painter.DIM else Painter.TEXT, maxWidth = 1100f)
        p.text("A  Play     X  Search     B  Back", 56f, 700f, 27f, Painter.DIM)

        val note = message ?: when {
            videos.isEmpty() -> "Press A to search. Videos you watch will appear here."
            else -> null
        }
        if (note != null) {
            p.paragraph(note, 88f, 240f, 38f, Painter.DIM, maxWidth = 1100f, maxLines = 6)
            return
        }
        // Two rows of three, scrolled so the focused row stays visible.
        // It only scrolls when it has to: hovering must not move the list.
        val row = focus / COLUMNS
        firstRow = if (focus < 0) 0 else firstRow.coerceIn((row - 1).coerceAtLeast(0), row)
        for (slot in 0 until COLUMNS * 2) {
            val i = firstRow * COLUMNS + slot
            val v = videos.getOrNull(i) ?: break
            val x = 56f + slot % COLUMNS * 398f
            val y = 124f + slot / COLUMNS * 276f
            if (i == focus) {
                p.box(x - 8, y - 4, 388f, 268f, Painter.CARD_FOCUS, 14f)
                p.focusRing(x - 3, y + 1, 378f, 258f, 16f)
            }
            p.target(x, y, 372f, 260f, hover = { focus = i }) { focus = i; onPad(Pad.CONFIRM) }
            p.box(x, y, 372f, 186f, Painter.CARD, 8f)
            YouTube.cachedThumbnail(v.thumbnail)?.let { p.bitmap(it, x, y, 372f, 186f) }
            if (v.seconds > 0) {
                p.box(x + 262f, y + 146f, 104f, 36f, Painter.SCRIM, 8f)
                p.text(clock(v.seconds * 1000), x + 314f, y + 173f, 25f, align = android.graphics.Paint.Align.CENTER, maxWidth = 100f)
            }
            p.text(v.title, x + 4, y + 220f, 27f, bold = true, maxWidth = 362f)
            p.text(v.channel, x + 4, y + 250f, 23f, Painter.DIM, maxWidth = 362f)
        }
    }

    override fun onPad(pad: Pad): Boolean {
        when (pad) {
            Pad.LEFT -> if (focus > 0) focus--
            Pad.RIGHT -> if (focus in 0 until videos.lastIndex) focus++
            Pad.UP -> focus = if (focus < COLUMNS) -1 else focus - COLUMNS
            Pad.DOWN -> focus = when {
                videos.isEmpty() -> -1
                focus < 0 -> 0
                else -> (focus + COLUMNS).coerceAtMost(videos.lastIndex)
            }
            Pad.SEARCH -> openKeyboard()
            Pad.CONFIRM -> if (focus < 0) openKeyboard() else videos.getOrNull(focus)?.let {
                host.push(PlayerPage(host, it.url, it.title))
            }
            else -> return false
        }
        if (focus >= videos.size - COLUMNS) loadMore()
        return true
    }

    private fun openKeyboard(initial: String = "") =
        host.push(KeyboardPage(host, "Search YouTube", initial = initial, onDone = ::search))

    /** Typing starts a search right away. */
    override fun onKey(event: KeyEvent): Boolean {
        val typed = event.unicodeChar.takeIf { it > 0 && !event.isCtrlPressed }?.toChar()
        if (typed == null || !typed.isLetterOrDigit()) return false
        openKeyboard(typed.toString())
        return true
    }

    override fun onClick() {
        if (videos.isEmpty()) openKeyboard()
    }

    private fun search(text: String) {
        query = text
        videos = emptyList()
        results = null
        focus = -1
        message = "Searching…"
        host.invalidate()
        job?.cancel()
        job = host.scope.launch {
            try {
                val r = YouTube.search(text)
                results = r
                videos = r.videos
                message = if (videos.isEmpty()) "Nothing found for “$text”." else null
                focus = if (videos.isEmpty()) -1 else 0
                loadThumbnails()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = "Search failed: ${e.message ?: e.javaClass.simpleName}\nCheck the internet connection and press A to try again."
            }
            host.invalidate()
        }
    }

    private fun loadMore() {
        val current = results ?: return
        if (current.next == null || job?.isActive == true) return
        job = host.scope.launch {
            val more = try {
                YouTube.more(current)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@launch // scrolling again retries
            }
            results = more
            videos = (videos + more.videos).distinctBy { it.url }
            loadThumbnails()
            host.invalidate()
        }
    }

    private fun loadThumbnails() = videos.mapNotNull { it.thumbnail }.filter { YouTube.cachedThumbnail(it) == null }
        .takeLast(40).forEach { url ->
            host.scope.launch { if (YouTube.thumbnail(url) != null) host.invalidate() }
        }

    private companion object {
        const val COLUMNS = 3
    }
}

@OptIn(UnstableApi::class)
class PlayerPage(
    host: TheaterHost,
    private var url: String,
    private var title: String,
    /** Files on the phone instead of YouTube; [url] is one of them. */
    private val files: List<LocalMedia> = emptyList(),
) : Page(host) {
    private val file get() = files.firstOrNull { it.url == url }
    private val isMusic get() = file?.isAudio == true
    private val main = Handler(Looper.getMainLooper())
    private val history = if (files.isEmpty()) WatchHistory(host.activity) else WatchHistory(host.activity, "local_history", 200)
    private var player: ExoPlayer? = null
    private var playable: Playable? = null
    private var error: String? = null
    private var controlsUntil = 0L
    private var resumeOnShow = true
    private var retried = false
    private var job: Job

    override val showsContent = true

    /** Without controls, draw no layer at all instead of an invisible one over the video. */
    override val showsPanel: Boolean
        get() {
            val pl = player ?: return true
            return isMusic || error != null || !pl.playWhenReady || System.currentTimeMillis() <= controlsUntil ||
                pl.playbackState == Player.STATE_BUFFERING || pl.playbackState == Player.STATE_ENDED
        }

    private val tick = object : Runnable {
        override fun run() {
            host.invalidate()
            main.postDelayed(this, 500)
        }
    }

    init {
        job = host.scope.launch { load(history.position(url)) }
    }

    private suspend fun load(startMs: Long) {
        try {
            val stream = file?.let { Playable(it.title, it.subtitle, null, it.seconds, video = it.url) }
                ?: YouTube.resolve(url, host.settings.current.maxVideoHeight)
            playable = stream
            title = stream.title
            start(stream, startMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "This cannot be played.\n${e.message ?: e.javaClass.simpleName}"
        }
        host.invalidate()
    }

    private fun start(stream: Playable, startMs: Long) {
        val data = if (files.isEmpty()) ChunkedDataSource.Factory() else DefaultDataSource.Factory(host.activity)
        fun file(u: String) = ProgressiveMediaSource.Factory(data).createMediaSource(MediaItem.fromUri(u))
        val source = when {
            stream.hls != null -> HlsMediaSource.Factory(data).createMediaSource(MediaItem.fromUri(stream.hls))
            stream.audio != null -> MergingMediaSource(file(checkNotNull(stream.video)), file(stream.audio))
            else -> file(checkNotNull(stream.video))
        }
        // Resuming a few seconds before the end is never what one wants.
        val from = if (stream.seconds > 0 && startMs > stream.seconds * 1000 - 15_000) 0L else startMs
        player = ExoPlayer.Builder(host.activity).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true,
            )
            setHandleAudioBecomingNoisy(true)
            setVideoSurface(host.content.surface)
            addListener(object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width > 0) host.content.setBufferSize(videoSize.width, videoSize.height)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) retried = false
                    if (playbackState == Player.STATE_ENDED && isMusic) main.post { skip(1) }
                    showControls()
                }

                override fun onPlayerError(e: PlaybackException) = onError(e)
            })
            if (from > 0) setMediaSource(source, from) else setMediaSource(source)
            playWhenReady = resumeOnShow
            prepare()
        }
        showControls()
    }

    /** Media links expire after some hours; fetch fresh ones once. */
    private fun onError(e: PlaybackException) {
        val at = player?.currentPosition ?: 0L
        player?.release()
        player = null
        if (!retried) {
            retried = true
            host.scope.launch { load(at) }
        } else {
            error = "Playback stopped: ${e.errorCodeName}\nPress A to try again."
            host.invalidate()
        }
    }

    override fun onShow() {
        if (resumeOnShow) player?.play()
        main.post(tick)
    }

    override fun onHide() {
        resumeOnShow = player?.playWhenReady ?: resumeOnShow
        player?.pause()
        remember()
        main.removeCallbacks(tick)
    }

    override fun onClose() {
        job.cancel()
        player?.release()
        player = null
    }

    private fun remember() {
        if (isMusic) return
        val p = playable ?: return
        val position = player?.currentPosition ?: return
        history.save(Video(url, p.title, p.channel, p.seconds, p.thumbnail), position)
    }

    /** The song before or after this one. */
    private fun skip(by: Int) {
        val next = files.getOrNull(files.indexOfFirst { it.url == url } + by) ?: return
        job.cancel()
        player?.release()
        player = null
        url = next.url
        title = next.title
        retried = false
        job = host.scope.launch { load(0L) }
        host.invalidate()
    }

    private fun showControls() {
        controlsUntil = System.currentTimeMillis() + 3500
        host.invalidate()
    }

    override fun draw(p: Painter) {
        val pl = player
        val failure = error
        if (failure != null) {
            p.background()
            p.paragraph(failure, 88f, 280f, 40f)
            p.text("A  Try again     B  Back", 88f, 640f, 30f, Painter.DIM)
            return
        }
        if (pl == null) {
            p.background()
            p.paragraph(title, 88f, 280f, 44f, bold = true, maxLines = 2)
            p.text("Loading…", 88f, 430f, 36f, Painter.DIM)
            return
        }
        val buffering = pl.playbackState == Player.STATE_BUFFERING
        val ended = pl.playbackState == Player.STATE_ENDED
        if (buffering) {
            p.box(510f, 310f, 260f, 90f, Painter.SCRIM)
            p.text("Loading…", 640f, 368f, 38f, align = android.graphics.Paint.Align.CENTER)
        }
        if (isMusic) {
            p.background()
            p.text("♪", 640f, 250f, 170f, Painter.ACCENT, align = android.graphics.Paint.Align.CENTER)
            p.text(title, 640f, 370f, 52f, bold = true, align = android.graphics.Paint.Align.CENTER)
            p.text(file?.subtitle.orEmpty(), 640f, 430f, 34f, Painter.DIM, align = android.graphics.Paint.Align.CENTER)
        } else if (pl.playWhenReady && !ended && System.currentTimeMillis() > controlsUntil) return
        p.box(0f, 500f, 1280f, 220f, Painter.SCRIM, 0f)
        if (!isMusic) p.text(title, 56f, 560f, 38f, bold = true)
        val duration = pl.duration
        if (duration > 0 && !pl.isCurrentMediaItemLive) {
            val done = (pl.currentPosition.toFloat() / duration).coerceIn(0f, 1f)
            p.box(56f, 590f, 1168f, 14f, 0xFF4A5268.toInt(), 7f)
            p.box(56f, 590f, 1168f * done, 14f, Painter.ACCENT, 7f)
            if (pl.isCurrentMediaItemSeekable) p.target(56f, 570f, 1168f, 54f) { at ->
                pl.seekTo((duration * at).toLong())
                showControls()
            }
            p.text("${clock(pl.currentPosition)} / ${clock(duration)}", 56f, 648f, 30f)
        } else {
            p.text("Live", 56f, 648f, 30f, Painter.BAD)
        }
        val a = when { ended -> "Replay"; pl.playWhenReady -> "Pause"; else -> "Play" }
        p.text("A  $a     ‹ ›  10 seconds     ︿ ﹀  ${if (isMusic) "Song" else "1 minute"}     B  Back", 1224f, 648f, 27f, Painter.DIM, maxWidth = 880f, align = android.graphics.Paint.Align.RIGHT)
    }

    override fun onPad(pad: Pad): Boolean {
        if (pad == Pad.CONFIRM && error != null) {
            error = null
            retried = false
            host.scope.launch { load(history.position(url)) }
            return true
        }
        val pl = player ?: return false
        when (pad) {
            Pad.CONFIRM -> if (pl.playbackState == Player.STATE_ENDED) {
                pl.seekTo(0); pl.play()
            } else {
                pl.playWhenReady = !pl.playWhenReady
            }
            Pad.LEFT -> seek(pl, -10)
            Pad.RIGHT -> seek(pl, 10)
            Pad.UP -> if (isMusic) skip(-1) else seek(pl, 60)
            Pad.DOWN -> if (isMusic) skip(1) else seek(pl, -60)
            Pad.MENU -> Unit // just show the controls
            else -> return false
        }
        showControls()
        return true
    }

    override fun onClick() {
        onPad(Pad.CONFIRM)
    }

    override fun onMouseMove() = showControls()

    override fun onWheel(direction: Int) = host.activity.getSystemService(AudioManager::class.java)
        .adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)

    private fun seek(p: ExoPlayer, seconds: Int) {
        if (!p.isCurrentMediaItemSeekable) return
        val end = if (p.duration > 0) p.duration else Long.MAX_VALUE
        p.seekTo((p.currentPosition + seconds * 1000L).coerceIn(0, end))
    }
}
