/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.youtube

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import kotlin.math.min

/**
 * Reads YouTube media files as a series of bounded ranges. YouTube slows
 * open-ended requests down to roughly playback speed, which makes starting
 * and seeking sluggish; bounded ones run at full speed.
 */
@OptIn(UnstableApi::class)
class ChunkedDataSource(private val upstream: DataSource) : DataSource {
    private var spec: DataSpec? = null
    private var position = 0L
    private var end = 0L
    private var chunkEnd = 0L

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val total = totalLength(dataSpec.uri)
        if (total == null) { // not a plain media file, e.g. an HLS playlist
            spec = null
            return upstream.open(dataSpec)
        }
        spec = dataSpec
        position = dataSpec.position
        end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) total else min(total, position + dataSpec.length)
        if (position < end) openChunk() else chunkEnd = position
        return end - position
    }

    private fun openChunk() {
        val base = checkNotNull(spec)
        val length = min(CHUNK_BYTES, end - position)
        upstream.open(base.buildUpon().setPosition(position).setLength(length).build())
        chunkEnd = position + length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (spec == null) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (position >= end) return C.RESULT_END_OF_INPUT
        if (position >= chunkEnd) {
            upstream.close()
            openChunk()
        }
        val n = upstream.read(buffer, offset, min(length.toLong(), chunkEnd - position).toInt())
        if (n == C.RESULT_END_OF_INPUT) throw java.io.EOFException("Media chunk ended early")
        position += n
        return n
    }

    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() = upstream.close()

    class Factory : DataSource.Factory {
        private val http = DefaultHttpDataSource.Factory()
            .setUserAgent(YouTube.USER_AGENT)
            .setAllowCrossProtocolRedirects(false)

        override fun createDataSource(): DataSource = ChunkedDataSource(http.createDataSource())
    }

    private companion object {
        const val CHUNK_BYTES = 2L * 1024 * 1024

        /** YouTube states the exact file size in the URL. */
        fun totalLength(uri: Uri): Long? =
            if (uri.isHierarchical && uri.path == "/videoplayback") uri.getQueryParameter("clen")?.toLongOrNull() else null
    }
}
