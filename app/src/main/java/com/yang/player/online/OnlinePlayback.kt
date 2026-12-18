package com.yang.player.online

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import com.yang.player.data.ServerLibrary
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@UnstableApi
object OnlinePlayback {
    @Volatile private var cache: SimpleCache? = null
    @Volatile private var videoCache: SimpleCache? = null
    private val warming = ThreadPoolExecutor(1, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(1), ThreadPoolExecutor.DiscardOldestPolicy())
    private fun cache(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(context.applicationContext.cacheDir.resolve("online_audio_v3"),
            LeastRecentlyUsedCacheEvictor(256L * 1024 * 1024), StandaloneDatabaseProvider(context.applicationContext))
            .also { cache = it }
    }

    private fun onlineFactory(context: Context): CacheDataSource.Factory {
        val http = DefaultHttpDataSource.Factory().setUserAgent(OnlineAudio.UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12_000).setReadTimeoutMs(25_000)
        val ranges = DataSource.Factory { YouTubeRangeDataSource(http.createDataSource()) }
        val resolving = DataSource.Factory {
            var reportedUri: Uri? = null
            val delegate = ResolvingDataSource(ranges.createDataSource()) { spec ->
                reportedUri = spec.uri
                if (OnlineAudio.isOnline(spec.uri)) spec.withUri(Uri.parse(OnlineAudio.resolve(spec.uri).url)) else spec
            }
            object : DataSource by delegate {
                // CacheDataSource must never persist the signed CDN URL as a permanent redirect.
                override fun getUri(): Uri? = reportedUri ?: delegate.uri
            }
        }
        return CacheDataSource.Factory().setCache(cache(context)).setUpstreamDataSourceFactory(resolving)
            .setCacheKeyFactory { spec ->
                if (OnlineAudio.isOnline(spec.uri)) {
                    val stream = Uri.parse(OnlineAudio.resolve(spec.uri).url)
                    "yt:${spec.uri.lastPathSegment}:${stream.getQueryParameter("itag")}"
                } else spec.key ?: spec.uri.toString()
            }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun videoFactory(context: Context): DataSource.Factory {
        val app = context.applicationContext
        val storage = videoCache ?: synchronized(this) {
            videoCache ?: SimpleCache(
                app.cacheDir.resolve("online_video_v1"),
                LeastRecentlyUsedCacheEvictor(160L * 1024 * 1024),
                StandaloneDatabaseProvider(app)
            ).also { videoCache = it }
        }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(OnlineAudio.UA)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(8_000)
            .setReadTimeoutMs(15_000)
        // Limit the size of each cache fragment written to disk.
        val sinkFactory = CacheDataSink.Factory()
            .setCache(storage)
            .setFragmentSize(2L * 1024 * 1024)
        return CacheDataSource.Factory()
            .setCache(storage)
            .setUpstreamDataSourceFactory(http)
            .setCacheWriteDataSinkFactory(sinkFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun factory(context: Context): DataSource.Factory {
        val app = context.applicationContext
        return DataSource.Factory {
            object : DataSource {
                private var source: DataSource? = null
                private var libraryUri: Uri? = null
                private var openedSpec: DataSpec? = null
                private var bytesRead = 0L
                private var refreshAttempts = 0
                private val listeners = mutableListOf<TransferListener>()
                override fun addTransferListener(listener: TransferListener) { listeners.add(listener); source?.addTransferListener(listener) }
                override fun open(spec: DataSpec): Long {
                    openedSpec = spec
                    bytesRead = 0
                    refreshAttempts = 0
                    val online = OnlineAudio.isOnline(spec.uri)
                    // Keep the stable identity when the extractor reopens the source after a seek.
                    libraryUri = spec.uri.takeIf { online || it.scheme == ServerLibrary.SCHEME }
                    if (spec.uri.scheme == ServerLibrary.SCHEME) {
                        val ds = DefaultHttpDataSource.Factory()
                            .setConnectTimeoutMs(6_000).setReadTimeoutMs(15_000).createDataSource()
                        listeners.forEach(ds::addTransferListener)
                        source = ds
                        libraryUri = spec.uri
                        return ds.open(spec.withUri(ServerLibrary.stream(app, spec.uri)))
                    }

                    fun create() = (if (online) onlineFactory(app) else DefaultDataSource.Factory(app)).createDataSource().also { ds ->
                        listeners.forEach(ds::addTransferListener)
                        source = ds
                    }
                    return try { create().open(spec) } catch (error: HttpDataSource.InvalidResponseCodeException) {
                        if (!online || error.responseCode !in listOf(403, 410)) throw error
                        source?.close()
                        OnlineAudio.invalidate(spec.uri)
                        create().open(spec)
                    }
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val count = try {
                        checkNotNull(source).read(buffer, offset, length)
                    } catch (error: IOException) {
                        val spec = openedSpec ?: throw error
                        val recoverableHttp = error is HttpDataSource.InvalidResponseCodeException && error.responseCode in listOf(403, 410)
                        val recoverableEof = error is java.io.EOFException
                        if (!OnlineAudio.isOnline(spec.uri) || refreshAttempts >= 3 || (!recoverableHttp && !recoverableEof)) throw error
                        refreshAttempts++
                        source?.close()
                        OnlineAudio.invalidate(spec.uri)
                        val resumed = onlineFactory(app).createDataSource()
                        listeners.forEach(resumed::addTransferListener)
                        source = resumed
                        resumed.open(spec.subrange(bytesRead))
                        resumed.read(buffer, offset, length)
                    }
                    if (count > 0) bytesRead += count
                    return count
                }
                override fun getUri(): Uri? = libraryUri ?: source?.uri
                override fun getResponseHeaders(): Map<String, List<String>> = source?.responseHeaders.orEmpty()
                override fun close() { source?.close(); source = null; libraryUri = null; openedSpec = null }
            }
        }
    }

    fun prefetch(context: Context, uri: String, maxBytes: Long = 128L * 1024) {
        if (!uri.startsWith("yangyoutube://")) return
        val bytes = maxBytes.coerceAtLeast(64L * 1024)
        warming.execute {
            runCatching {
                val source = onlineFactory(context).createDataSource()
                try {
                    CacheWriter(source, DataSpec.Builder().setUri(uri).setLength(bytes).build(), ByteArray(16 * 1024), null).cache()
                } finally { source.close() }
            }
        }
    }
}
