package com.yang.player.online

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.EOFException
import java.io.IOException

/** Reads bounded CDN requests with larger chunks and mid-stream range recovery. */
@UnstableApi
internal class YouTubeRangeDataSource(private val upstream: DataSource) : DataSource {
    private var request: DataSpec? = null
    private var remaining = 0L
    private var rangeRemaining = 0L
    private var position = 0L
    private var ranged = false
    private var opened = false

    override fun addTransferListener(listener: TransferListener) = upstream.addTransferListener(listener)

    override fun open(dataSpec: DataSpec): Long {
        request = dataSpec
        position = dataSpec.position
        val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        ranged = total != null && total > position
        if (!ranged) {
            opened = true
            return upstream.open(dataSpec)
        }
        remaining = total!! - position
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) remaining = minOf(remaining, dataSpec.length)
        openRangeWithRetry()
        return remaining
    }

    private fun openRangeWithRetry() {
        var attempt = 0
        while (true) {
            try {
                openRange()
                return
            } catch (error: IOException) {
                if (!shouldRetry(error) || attempt >= MAX_RANGE_RETRIES) throw error
                closeRangeQuietly()
                SystemClock.sleep(RETRY_BACKOFF_MS[attempt])
                attempt++
            }
        }
    }

    private fun openRange() {
        rangeRemaining = minOf(remaining, CHUNK_BYTES)
        opened = true
        val base = checkNotNull(request)
        try {
            upstream.open(base.buildUpon().setPosition(position).setLength(rangeRemaining).build())
        } catch (error: IOException) {
            android.util.Log.w("V60Online", "Audio range $position + $rangeRemaining, remaining $remaining", error)
            throw error
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!ranged) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT

        var attempt = 0
        while (true) {
            if (rangeRemaining == 0L) {
                closeRangeQuietly()
                openRangeWithRetry()
            }
            try {
                val count = upstream.read(buffer, offset, minOf(length.toLong(), rangeRemaining).toInt())
                if (count == C.RESULT_END_OF_INPUT) {
                    throw EOFException("Incomplete YouTube audio range")
                }
                position += count
                remaining -= count
                rangeRemaining -= count
                return count
            } catch (error: IOException) {
                if (!shouldRetry(error) || attempt >= MAX_RANGE_RETRIES) throw error
                closeRangeQuietly()
                SystemClock.sleep(RETRY_BACKOFF_MS[attempt])
                attempt++
                openRangeWithRetry()
            }
        }
    }

    private fun shouldRetry(error: IOException): Boolean {
        if (error is HttpDataSource.InvalidResponseCodeException &&
            (error.responseCode == 403 || error.responseCode == 410)
        ) {
            return false
        }
        return true
    }

    private fun closeRange() {
        if (opened) {
            opened = false
            upstream.close()
        }
    }

    private fun closeRangeQuietly() {
        runCatching { closeRange() }
        opened = false
    }

    override fun getUri(): Uri? = upstream.uri
    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
    override fun close() {
        try {
            closeRange()
        } finally {
            request = null
            ranged = false
            remaining = 0
            rangeRemaining = 0
        }
    }

    companion object {
        private const val CHUNK_BYTES = 1_536L * 1024L
        private const val MAX_RANGE_RETRIES = 3
        private val RETRY_BACKOFF_MS = longArrayOf(150L, 350L, 700L)
    }
}
