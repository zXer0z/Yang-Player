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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@UnstableApi
object OnlinePlayback {
    private const val DEFAULT_PREFETCH_BYTES = 384L * 1024L

    fun warmUp() = OnlineAudio.warmUpAsync()

    @Volatile private var cache: SimpleCache? = null
    @Volatile private var videoCache: SimpleCache? = null
    private val inFlightPrefetch = ConcurrentHashMap.newKeySet<String>()
    private val warming = ThreadPoolExecutor(
        1, 2, 20, TimeUnit.SECONDS,
        ArrayBlockingQueue(8),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )

    private fun cache(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            context.applicationContext.cacheDir.resolve("online_audio_v4"),
            LeastRecentlyUsedCacheEvictor(384L * 1024 * 1024),
            StandaloneDatabaseProvider(context.applicationContext)
        ).also {
            cache = it
            val legacy = context.applicationContext.cacheDir.resolve("online_audio_v3")
            if (legacy.exists()) {
                Thread({ runCatching { legacy.deleteRecursively() } }, "YangCacheCleanup").start()
            }
        }
    }

    private fun onlineFactory(
        context: Context,
        onResolvedUrl: ((String) -> Unit)? = null
    ): CacheDataSource.Factory {
        // Leave factory-level userAgent unset so per-DataSpec User-Agent headers from
        // InnerTube fast-path clients (ANDROID_VR / IOS / TVHTML5) are preserved verbatim.
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(12_000).setReadTimeoutMs(25_000)
        val ranges = DataSource.Factory { YouTubeRangeDataSource(http.createDataSource()) }
        val resolving = DataSource.Factory {
            var reportedUri: Uri? = null
            val delegate = ResolvingDataSource(ranges.createDataSource()) { spec ->
                reportedUri = spec.uri
                if (OnlineAudio.isOnline(spec.uri)) {
                    val resolved = OnlineAudio.resolve(spec.uri)
                    onResolvedUrl?.invoke(resolved.url)
                    val headers = LinkedHashMap(spec.httpRequestHeaders).apply {
                        put("User-Agent", resolved.userAgent)
                    }
                    spec.buildUpon()
                        .setUri(Uri.parse(resolved.url))
                        .setHttpRequestHeaders(headers)
                        .build()
                } else if ("User-Agent" !in spec.httpRequestHeaders) {
                    val headers = LinkedHashMap(spec.httpRequestHeaders).apply {
                        put("User-Agent", OnlineAudio.UA)
                    }
                    spec.buildUpon().setHttpRequestHeaders(headers).build()
                } else {
                    spec
                }
            }
            object : DataSource by delegate {
                // CacheDataSource must never persist the signed CDN URL as a permanent redirect.
                override fun getUri(): Uri? = reportedUri ?: delegate.uri
            }
        }
        return CacheDataSource.Factory()
            .setCache(cache(context))
            .setUpstreamDataSourceFactory(resolving)
            .setCacheKeyFactory { spec ->
                if (OnlineAudio.isOnline(spec.uri)) {
                    "yt:${spec.uri.lastPathSegment}"
                } else {
                    spec.key ?: spec.uri.toString()
                }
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
                private var resolvedUrl: String? = null
                private var resolvedItag: String? = null
                private var bytesRead = 0L
                private var refreshAttempts = 0
                private val listeners = mutableListOf<TransferListener>()
                override fun addTransferListener(listener: TransferListener) { listeners.add(listener); source?.addTransferListener(listener) }
                override fun open(spec: DataSpec): Long {
                    openedSpec = spec
                    resolvedUrl = null
                    resolvedItag = null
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

                    fun create() = (if (online) onlineFactory(app) { url ->
                        resolvedUrl = url
                        resolvedItag = OnlineAudio.extractQueryParam(url, "itag")
                    } else DefaultDataSource.Factory(app))
                        .createDataSource().also { ds ->
                            listeners.forEach(ds::addTransferListener)
                            source = ds
                        }

                    var attempt = 0
                    while (true) {
                        try {
                            return create().open(spec)
                        } catch (error: HttpDataSource.InvalidResponseCodeException) {
                            if (!online || error.responseCode !in listOf(403, 410)) throw error
                            source?.close()
                            if (spec.position > 0L) {
                                // Mid-stream seek/reopen: drop fast-path and refresh the exact same itag so bytes stay aligned.
                                if (attempt >= 1 || resolvedItag == null) throw error
                                runCatching { OnlineAudio.markFastPathFailed(spec.uri) }
                                val refreshed = OnlineAudio.resolveSameItag(spec.uri, resolvedItag)
                                resolvedUrl = refreshed.url
                                resolvedItag = OnlineAudio.extractQueryParam(refreshed.url, "itag")
                            } else {
                                if (attempt >= 2) throw error
                                runCatching { cache(app).removeResource("yt:${spec.uri.lastPathSegment}") }
                                if (attempt == 0) {
                                    OnlineAudio.invalidateFormat(spec.uri, resolvedUrl)
                                } else {
                                    OnlineAudio.invalidate(spec.uri)
                                }
                                resolvedUrl = null
                                resolvedItag = null
                            }
                            attempt++
                        }
                    }
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val count = try {
                        checkNotNull(source).read(buffer, offset, length)
                    } catch (error: IOException) {
                        val spec = openedSpec ?: throw error
                        val recoverableHttp = error is HttpDataSource.InvalidResponseCodeException && error.responseCode in listOf(403, 410)
                        val recoverableEof = error is java.io.EOFException
                        if (!OnlineAudio.isOnline(spec.uri) || refreshAttempts >= 2 || (!recoverableHttp && !recoverableEof)) throw error
                        refreshAttempts++
                        source?.close()
                        val targetOffset = spec.position + bytesRead
                        if (targetOffset == 0L && recoverableHttp) {
                            runCatching { cache(app).removeResource("yt:${spec.uri.lastPathSegment}") }
                            OnlineAudio.invalidateFormat(spec.uri, resolvedUrl)
                            resolvedUrl = null
                            resolvedItag = null
                        } else {
                            // Never splice a different itag mid-stream into SimpleCache or the extractor.
                            val itag = resolvedItag ?: throw error
                            if (recoverableHttp) {
                                runCatching { OnlineAudio.markFastPathFailed(spec.uri) }
                            }
                            val refreshed = OnlineAudio.resolveSameItag(spec.uri, itag)
                            resolvedUrl = refreshed.url
                            resolvedItag = OnlineAudio.extractQueryParam(refreshed.url, "itag")
                        }
                        val resumed = onlineFactory(app) { url ->
                            resolvedUrl = url
                            resolvedItag = OnlineAudio.extractQueryParam(url, "itag")
                        }.createDataSource()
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
                override fun close() { source?.close(); source = null; libraryUri = null; openedSpec = null; resolvedUrl = null; resolvedItag = null }
            }
        }
    }

    fun prefetch(context: Context, uri: String, maxBytes: Long = DEFAULT_PREFETCH_BYTES) {
        if (!uri.startsWith("yangyoutube://")) return
        val videoId = Uri.parse(uri).lastPathSegment?.takeIf { it.isNotBlank() } ?: return
        val cacheKey = "yt:$videoId"
        val bytes = maxBytes.coerceAtLeast(64L * 1024L)
        if (!inFlightPrefetch.add(cacheKey)) return
        val app = context.applicationContext
        warming.execute {
            try {
                val diskCache = cache(app)
                if (diskCache.getCachedBytes(cacheKey, 0L, bytes) >= bytes) return@execute
                var prefetchedUrl: String? = null
                val source = onlineFactory(app) { prefetchedUrl = it }.createDataSource()
                try {
                    CacheWriter(
                        source,
                        DataSpec.Builder().setUri(uri).setKey(cacheKey).setLength(bytes).build(),
                        ByteArray(16 * 1024),
                        null
                    ).cache()
                } catch (error: HttpDataSource.InvalidResponseCodeException) {
                    if (error.responseCode in listOf(403, 410)) {
                        runCatching { OnlineAudio.invalidateFormat(Uri.parse(uri), prefetchedUrl) }
                    }
                } finally {
                    source.close()
                }
            } catch (_: Throwable) {
                // Best-effort preload; playback will resolve on demand if needed.
            } finally {
                inFlightPrefetch.remove(cacheKey)
            }
        }
    }

    fun prefetchQueue(context: Context, uris: List<String>, maxBytes: Long = DEFAULT_PREFETCH_BYTES) {
        uris.asSequence()
            .filter { it.startsWith("yangyoutube://") }
            .distinct()
            .take(2)
            .forEach { prefetch(context, it, maxBytes) }
    }

    fun isTrackCached(context: Context, uri: String): Boolean {
        if (!uri.startsWith("yangyoutube://")) return false
        val videoId = Uri.parse(uri).lastPathSegment?.takeIf { it.isNotBlank() } ?: return false
        val cacheKey = "yt:$videoId"
        return runCatching {
            val diskCache = cache(context.applicationContext)
            val contentLength = androidx.media3.datasource.cache.ContentMetadata.getContentLength(
                diskCache.getContentMetadata(cacheKey)
            )
            val cachedBytes = diskCache.getCachedBytes(cacheKey, 0L, Long.MAX_VALUE)
            (contentLength > 0L && cachedBytes >= contentLength) || cachedBytes >= 1_500_000L
        }.getOrDefault(false)
    }

    fun cacheFullTrack(context: Context, uri: String): Boolean {
        if (!uri.startsWith("yangyoutube://")) return false
        val videoId = Uri.parse(uri).lastPathSegment?.takeIf { it.isNotBlank() } ?: return false
        val cacheKey = "yt:$videoId"
        if (isTrackCached(context, uri)) return true
        if (!inFlightPrefetch.add(cacheKey)) return false
        val app = context.applicationContext
        var resolvedUrl: String? = null
        return try {
            val source = onlineFactory(app) { resolvedUrl = it }.createDataSource()
            try {
                CacheWriter(
                    source,
                    DataSpec.Builder().setUri(uri).setKey(cacheKey).build(),
                    ByteArray(32 * 1024),
                    null
                ).cache()
                true
            } catch (error: HttpDataSource.InvalidResponseCodeException) {
                if (error.responseCode in listOf(403, 410)) {
                    runCatching { OnlineAudio.invalidateFormat(Uri.parse(uri), resolvedUrl) }
                }
                false
            } finally {
                source.close()
            }
        } catch (_: Throwable) {
            false
        } finally {
            inFlightPrefetch.remove(cacheKey)
        }
    }

    fun cacheStats(context: Context): Pair<Int, Long> = runCatching {
        val diskCache = cache(context.applicationContext)
        val count = diskCache.keys.count { key ->
            key.startsWith("yt:") && diskCache.getCachedBytes(key, 0L, Long.MAX_VALUE) >= 512L * 1024L
        }
        count to diskCache.cacheSpace
    }.getOrDefault(0 to 0L)

    fun clearAudioCache(context: Context) {
        runCatching {
            val diskCache = cache(context.applicationContext)
            diskCache.keys.toList().forEach { key ->
                runCatching { diskCache.removeResource(key) }
            }
        }
    }
}
