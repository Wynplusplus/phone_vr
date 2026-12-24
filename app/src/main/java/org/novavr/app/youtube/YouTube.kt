/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.youtube

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Locale
import java.util.concurrent.TimeUnit

data class Video(
    val url: String,
    val title: String,
    val channel: String,
    val seconds: Long,
    val thumbnail: String?,
)

class SearchResults(val videos: List<Video>, val query: SearchQueryHandler, val next: Page?)

/** What to hand to the player: HLS for live streams, else separate or combined files. */
data class Playable(
    val title: String,
    val channel: String,
    val thumbnail: String?,
    val seconds: Long,
    val hls: String? = null,
    val video: String? = null,
    val audio: String? = null,
)

/** YouTube access through NewPipe's extractor: no Google account, API key or Play Services. */
object YouTube {
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"

    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
    private val thumbnails = LruCache<String, Bitmap>(40)
    private val service get() = ServiceList.YouTube

    private val ready by lazy {
        val locale = Locale.getDefault()
        NewPipe.init(
            HttpDownloader(http),
            Localization(locale.language.ifEmpty { "en" }, locale.country.ifEmpty { null }),
            ContentCountry(locale.country.ifEmpty { "US" }),
        )
    }

    suspend fun search(text: String): SearchResults = withContext(Dispatchers.IO) {
        ready
        val query = service.searchQHFactory.fromQuery(text, listOf("videos"), "")
        val info = SearchInfo.getInfo(service, query)
        SearchResults(info.relatedItems.toVideos(), query, info.nextPage)
    }

    suspend fun more(previous: SearchResults): SearchResults = withContext(Dispatchers.IO) {
        val page = SearchInfo.getMoreItems(service, previous.query, previous.next)
        SearchResults(page.items.toVideos(), previous.query, page.nextPage)
    }

    suspend fun resolve(url: String, maxHeight: Int): Playable = withContext(Dispatchers.IO) {
        ready
        val info = StreamInfo.getInfo(service, url)
        val base = Playable(info.name, info.uploaderName.orEmpty(), info.thumbnails.maxByOrNull { it.width }?.url, info.duration)

        val video = info.videoOnlyStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.height in 1..maxHeight }
            // Highest resolution, then the codec phones of this class decode in hardware.
            .maxWithOrNull(compareBy({ it.height }, { codecRank(it.codec) }, { it.fps }))
        val audio = info.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxWithOrNull(
                compareBy({ if (it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL) 1 else 0 }, { it.averageBitrate }),
            )
        val muxed = info.videoStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.height }
        when {
            video != null && audio != null -> base.copy(video = video.content, audio = audio.content)
            !info.hlsUrl.isNullOrEmpty() -> base.copy(hls = info.hlsUrl)
            muxed != null -> base.copy(video = muxed.content)
            else -> throw IllegalStateException("YouTube offered no playable format for this video")
        }
    }

    suspend fun thumbnail(url: String): Bitmap? = thumbnails[url] ?: withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                val bytes = r.body.bytes()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }
        }.getOrNull()?.also { thumbnails.put(url, it) }
    }

    fun cachedThumbnail(url: String?): Bitmap? = url?.let { thumbnails[it] }

    private val VIDEO_LINK = Regex(
        """https?://(?:www\.|m\.|music\.)?(?:youtube\.com/(?:watch\?(?:[^\s#]*&)?v=|shorts/|live/|embed/)|youtu\.be/)([A-Za-z0-9_-]{11})""",
    )

    /** Finds a video link in shared text and returns it in canonical form. */
    fun findVideoUrl(text: String): String? =
        VIDEO_LINK.find(text)?.let { "https://www.youtube.com/watch?v=${it.groupValues[1]}" }

    internal fun codecRank(codec: String?): Int = when {
        codec == null -> 0
        codec.startsWith("avc") -> 3
        codec.startsWith("vp9") || codec.startsWith("vp09") -> 2
        else -> 1 // AV1: software decoding on most mid-range phones
    }

    private fun List<InfoItem>.toVideos() = filterIsInstance<StreamInfoItem>().map { i ->
        Video(i.url, i.name, i.uploaderName.orEmpty(), i.duration, i.thumbnails.maxByOrNull { it.width }?.url)
    }

    private class HttpDownloader(private val client: OkHttpClient) : Downloader() {
        override fun execute(request: Request): Response {
            val builder = okhttp3.Request.Builder()
                .url(request.url())
                .method(request.httpMethod(), request.dataToSend()?.toRequestBody())
                .header("User-Agent", USER_AGENT)
            request.headers().forEach { (name, values) ->
                builder.removeHeader(name)
                values.forEach { builder.addHeader(name, it) }
            }
            client.newCall(builder.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("Too many requests", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(), r.body.string(), r.request.url.toString())
            }
        }
    }
}

/** Recently watched videos with their resume position. Stays on the phone. */
class WatchHistory(context: Context, name: String = "watch_history", private val limit: Int = 24) {
    class Entry(val video: Video, val positionMs: Long)

    private val prefs = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun entries(): List<Entry> = runCatching {
        val a = JSONArray(prefs.getString("items", "[]"))
        List(a.length()) { a.getJSONObject(it) }.map {
            Entry(
                Video(
                    it.getString("url"), it.getString("title"), it.getString("channel"),
                    it.getLong("seconds"), it.optString("thumb").ifEmpty { null },
                ),
                it.getLong("pos"),
            )
        }
    }.getOrDefault(emptyList())

    fun position(url: String) = entries().firstOrNull { it.video.url == url }?.positionMs ?: 0L

    fun save(video: Video, positionMs: Long) {
        val all = listOf(Entry(video, positionMs)) + entries().filter { it.video.url != video.url }
        val json = JSONArray()
        all.take(limit).forEach {
            json.put(
                JSONObject().put("url", it.video.url).put("title", it.video.title).put("channel", it.video.channel)
                    .put("seconds", it.video.seconds).put("thumb", it.video.thumbnail.orEmpty()).put("pos", it.positionMs),
            )
        }
        prefs.edit { putString("items", json.toString()) }
    }
}
