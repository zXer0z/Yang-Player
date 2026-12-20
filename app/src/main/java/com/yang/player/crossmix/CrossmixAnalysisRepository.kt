// Adapted from Mochy-Music (GPL-3.0)
package com.yang.player.crossmix

import android.content.Context
import android.net.Uri
import android.util.LruCache
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Analyses tracks for crossmix and keeps them on disk; failed decodes are never cached. */
@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
class CrossmixAnalysisRepository(
    context: Context,
    private val dataSourceFactory: () -> DataSource.Factory,
) {
    private val appContext = context.applicationContext
    private val memory = LruCache<String, TrackAnalysis>(16)
    private val inFlight = ConcurrentHashMap<String, Deferred<TrackAnalysis?>>()
    private val failures = ConcurrentHashMap<String, String>()
    private val cacheDir = File(appContext.cacheDir, "crossmix-analysis-v2").also { it.mkdirs() }

    private val dispatcher = ThreadPoolExecutor(
        1,
        1,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(),
    ) { runnable ->
        Thread({
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "crossmix-analysis").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }.asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    fun release() {
        scope.coroutineContext[Job]?.cancel()
        dispatcher.close()
        memory.evictAll()
    }

    fun trimMemory() {
        memory.trimToSize(4)
        failures.clear()
    }

    suspend fun analyze(item: MediaItem, wholeTrack: Boolean): TrackAnalysis? {
        val uri = extractUri(item) ?: return null
        val mediaId = item.mediaId.ifBlank { uri.toString() }
        val cacheKey = item.localConfiguration?.customCacheKey?.takeIf { it.isNotBlank() } ?: mediaId
        usable(memory.get(mediaId), wholeTrack)?.let { return it }

        val key = "$mediaId|$wholeTrack"
        val job = inFlight.getOrPut(key) {
            scope.async {
                val timeoutMs = if (wholeTrack) 60_000L else 40_000L
                val startedAt = System.currentTimeMillis()
                var decodedUs = 0L
                try {
                    usable(read(mediaId), wholeTrack)?.also {
                        memory.put(mediaId, it)
                        failures.remove(mediaId)
                    } ?: (
                        withTimeoutOrNull(timeoutMs) {
                            decodeAndAnalyze(uri, cacheKey, wholeTrack) { decodedUs = it }
                        } ?: null.also {
                            failures[mediaId] = "timed out after ${timeoutMs / 1_000} s with ${decodedUs / 1_000_000} s decoded"
                        }
                        )?.also { analysis ->
                        failures.remove(mediaId)
                        android.util.Log.i(
                            "YangCrossmix",
                            "analysed $mediaId: ${analysis.analyzedMs / 1_000} s in ${(System.currentTimeMillis() - startedAt) / 1_000} s, bpm=${analysis.bpm}, beats=${analysis.beatsMs.size}, complete=${analysis.complete}",
                        )
                        keep(mediaId, analysis)
                    }
                } catch (error: Throwable) {
                    failures[mediaId] = error.message ?: error.javaClass.simpleName
                    null
                } finally {
                    inFlight.remove(key)
                }
            }
        }
        return job.await()
    }

    fun keep(mediaId: String, analysis: TrackAnalysis) {
        if (memory.get(mediaId)?.complete == true && !analysis.complete) return
        memory.put(mediaId, analysis)
        write(mediaId, analysis)
    }

    fun cached(mediaId: String): TrackAnalysis? = memory.get(mediaId)

    fun cachedFromDisk(mediaId: String): TrackAnalysis? =
        memory.get(mediaId) ?: read(mediaId)?.also { memory.put(mediaId, it) }

    fun lastFailure(mediaId: String): String? = failures[mediaId]

    private fun extractUri(item: MediaItem): Uri? =
        item.localConfiguration?.uri
            ?: item.requestMetadata.mediaUri
            ?: item.mediaMetadata.extras?.getString("yangUri")?.takeIf { it.isNotBlank() }?.let(Uri::parse)

    private fun usable(analysis: TrackAnalysis?, wholeTrack: Boolean): TrackAnalysis? =
        analysis?.takeIf { !wholeTrack || it.complete }

    private suspend fun decodeAndAnalyze(
        uri: Uri,
        mediaId: String,
        wholeTrack: Boolean,
        onProgress: (Long) -> Unit,
    ): TrackAnalysis {
        val analyzer = StreamingTrackAnalyzer()
        val limitUs = if (wholeTrack) MaxTrackMs * 1_000L else HeadMs * 1_000L
        val resampler = MonoResampler()
        val outcome = StreamPcmDecoder.decode(
            dataSourceFactory(), uri, mediaId, limitUs,
        ) { pcm, channels, sampleRate, presentationUs ->
            resampler.push(pcm, channels, sampleRate, analyzer)
            onProgress(presentationUs)
        }
        val lastPresentationUs = outcome.lastPresentationUs
        val durationUs = outcome.durationUs
        val wholeStream = outcome.reachedEnd && (durationUs <= 0L || lastPresentationUs >= durationUs - 3_000_000L)
        val complete = wholeStream || lastPresentationUs >= MaxTrackMs * 1_000L
        if (wholeTrack && !complete) {
            error("stream ended at ${lastPresentationUs / 1_000_000} s of ${durationUs / 1_000_000} s")
        }
        return analyzer.finish(complete = wholeTrack && complete)
            ?: error("only ${lastPresentationUs / 1_000_000} s of audio came through")
    }

    private fun read(mediaId: String): TrackAnalysis? = runCatching {
        val file = cacheFile(mediaId)
        if (!file.exists()) return null
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            if (input.readInt() != CacheVersion) return null
            TrackAnalysis(
                analyzedMs = input.readLong(),
                complete = input.readBoolean(),
                bpm = input.readFloat().takeUnless { it.isNaN() },
                bpmConfidence = input.readFloat(),
                beatsMs = input.readLongArray(),
                barBeats = input.readIntArray(),
                sectionBars = input.readIntArray(),
                key = input.readUTF().ifBlank { null },
                keyConfidence = input.readFloat(),
                leadingSilenceEndMs = input.readLong(),
                trailingSilenceStartMs = input.readLong(),
                energy = input.readFloatArray(),
                bass = input.readFloatArray(),
                brightness = input.readFloatArray(),
                vibe = Vibe(
                    energy = input.readFloat(),
                    danceability = input.readFloat(),
                    brightness = input.readFloat(),
                    bassWeight = input.readFloat(),
                    minor = input.readBoolean(),
                ),
                vocal = input.readFloatArray(),
                waveform = input.readFloatArray(),
            ).takeIf { analysis -> analysis.barBeats.all { it in analysis.beatsMs.indices } }
        }
    }.getOrNull()

    private fun write(mediaId: String, analysis: TrackAnalysis) = runCatching {
        val target = cacheFile(mediaId)
        val temp = File(target.parentFile, target.name + ".tmp")
        DataOutputStream(BufferedOutputStream(temp.outputStream())).use { out ->
            out.writeInt(CacheVersion)
            out.writeLong(analysis.analyzedMs)
            out.writeBoolean(analysis.complete)
            out.writeFloat(analysis.bpm ?: Float.NaN)
            out.writeFloat(analysis.bpmConfidence)
            out.writeLongArray(analysis.beatsMs)
            out.writeIntArray(analysis.barBeats)
            out.writeIntArray(analysis.sectionBars)
            out.writeUTF(analysis.key.orEmpty())
            out.writeFloat(analysis.keyConfidence)
            out.writeLong(analysis.leadingSilenceEndMs)
            out.writeLong(analysis.trailingSilenceStartMs)
            out.writeFloatArray(analysis.energy)
            out.writeFloatArray(analysis.bass)
            out.writeFloatArray(analysis.brightness)
            out.writeFloat(analysis.vibe.energy)
            out.writeFloat(analysis.vibe.danceability)
            out.writeFloat(analysis.vibe.brightness)
            out.writeFloat(analysis.vibe.bassWeight)
            out.writeBoolean(analysis.vibe.minor)
            out.writeFloatArray(analysis.vocal)
            out.writeFloatArray(analysis.waveform)
        }
        temp.renameTo(target)
        pruneDiskCache()
    }

    private fun pruneDiskCache() {
        val files = cacheDir.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: return
        if (files.size <= 500) return
        files.sortBy { it.lastModified() }
        for (i in 0 until files.size - 450) {
            files[i].delete()
        }
    }

    private fun cacheFile(mediaId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(mediaId.toByteArray())
        val hex = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xFF
            hex[i * 2] = HexChars[b ushr 4]
            hex[i * 2 + 1] = HexChars[b and 0x0F]
        }
        return File(cacheDir, String(hex))
    }

    private fun DataInputStream.readLongArray(): LongArray = LongArray(readInt().coerceIn(0, MaxCachedArray)) { readLong() }
    private fun DataInputStream.readFloatArray(): FloatArray = FloatArray(readInt().coerceIn(0, MaxCachedArray)) { readFloat() }
    private fun DataInputStream.readIntArray(): IntArray = IntArray(readInt().coerceIn(0, MaxCachedArray)) { readInt() }

    private fun DataOutputStream.writeLongArray(values: LongArray) {
        writeInt(values.size)
        values.forEach(::writeLong)
    }

    private fun DataOutputStream.writeFloatArray(values: FloatArray) {
        writeInt(values.size)
        values.forEach(::writeFloat)
    }

    private fun DataOutputStream.writeIntArray(values: IntArray) {
        writeInt(values.size)
        values.forEach(::writeInt)
    }

    companion object {
        private const val CacheVersion = 7
        private const val MaxCachedArray = 200_000
        private val HexChars = "0123456789abcdef".toCharArray()
        private const val HeadMs = 150_000L
        private const val MaxTrackMs = 15 * 60_000L

        /**
         * Reads lightweight BPM / key / Camelot / vibe metadata directly from the
         * on-disk Crossmix cache without instantiating an audio decoder.
         */
        fun readCachedTrackMeta(context: Context, song: com.yang.player.model.Song): TrackMixMeta? {
            val dir = File(context.applicationContext.cacheDir, "crossmix-analysis-v2")
            if (!dir.isDirectory) return null
            val keys = listOf(song.id, song.mediaUri).filter { it.isNotBlank() }.distinct()
            for (mediaId in keys) {
                val meta = readMetaFromFile(cacheFileFor(dir, mediaId))
                if (meta != null) return meta
            }
            return null
        }

        private fun cacheFileFor(dir: File, mediaId: String): File {
            val digest = MessageDigest.getInstance("SHA-256").digest(mediaId.toByteArray())
            val hex = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val b = digest[i].toInt() and 0xFF
                hex[i * 2] = HexChars[b ushr 4]
                hex[i * 2 + 1] = HexChars[b and 0x0F]
            }
            return File(dir, String(hex))
        }

        private fun readMetaFromFile(file: File): TrackMixMeta? = runCatching {
            if (!file.exists()) return null
            DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
                if (input.readInt() != CacheVersion) return null
                input.readLong() // analyzedMs
                input.readBoolean() // complete
                val bpm = input.readFloat().takeUnless { it.isNaN() || it <= 0f }
                input.readFloat() // bpmConfidence
                skipLongArray(input) // beatsMs
                skipIntArray(input) // barBeats
                skipIntArray(input) // sectionBars
                val key = input.readUTF().ifBlank { null }
                input.readFloat() // keyConfidence
                input.readLong() // leadingSilenceEndMs
                input.readLong() // trailingSilenceStartMs
                skipFloatArray(input) // energy
                skipFloatArray(input) // bass
                skipFloatArray(input) // brightness
                val vibe = Vibe(
                    energy = input.readFloat(),
                    danceability = input.readFloat(),
                    brightness = input.readFloat(),
                    bassWeight = input.readFloat(),
                    minor = input.readBoolean(),
                )
                TrackMixMeta(
                    bpm = bpm,
                    key = key,
                    camelot = Harmony.camelotCode(key),
                    vibe = vibe,
                )
            }
        }.getOrNull()

        private fun skipLongArray(input: DataInputStream) {
            val n = input.readInt().coerceIn(0, MaxCachedArray)
            var remaining = n.toLong() * 8L
            while (remaining > 0L) {
                val skipped = input.skip(remaining)
                if (skipped <= 0L) break
                remaining -= skipped
            }
        }

        private fun skipIntArray(input: DataInputStream) {
            val n = input.readInt().coerceIn(0, MaxCachedArray)
            var remaining = n.toLong() * 4L
            while (remaining > 0L) {
                val skipped = input.skip(remaining)
                if (skipped <= 0L) break
                remaining -= skipped
            }
        }

        private fun skipFloatArray(input: DataInputStream) = skipIntArray(input)
    }
}

/** Downmixes PCM-16 to mono and resamples to the analyser's rate, carrying phase between calls. */
private class MonoResampler {
    private val out = FloatArray(8_192)
    private var samples = ShortArray(0)
    private var count = 0
    private var position = 0.0
    private var previous = 0f

    fun push(pcm: java.nio.ShortBuffer, channels: Int, inputRate: Int, analyzer: StreamingTrackAnalyzer) {
        val step = inputRate.toDouble() / StreamingTrackAnalyzer.SampleRate
        val frames = pcm.remaining() / channels
        val total = frames * channels
        if (total <= 0) return
        if (samples.size < total) samples = ShortArray(total)
        pcm.get(samples, 0, total)
        val invScale = 1f / (32_768f * channels)
        var idx = 0
        for (frame in 0 until frames) {
            var sum = 0
            for (c in 0 until channels) sum += samples[idx++]
            val current = sum * invScale
            while (position <= 1.0) {
                out[count++] = previous + (current - previous) * position.toFloat()
                if (count == out.size) {
                    analyzer.feed(out, count)
                    count = 0
                }
                position += step
            }
            position -= 1.0
            previous = current
        }
        if (count > 0) {
            analyzer.feed(out, count)
            count = 0
        }
    }
}
