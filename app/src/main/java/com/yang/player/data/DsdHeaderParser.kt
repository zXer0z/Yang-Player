package com.yang.player.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.charset.Charset

data class DsdInfo(
    val dsdRateHz: Int,
    val durationMs: Long,
    val channels: Int,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null
)

/** Fast, read-only DSF / uncompressed DSDIFF header & optional ID3 parser. */
object DsdHeaderParser {
    fun parse(context: Context, uri: Uri): DsdInfo? {
        return try {
            if ("file".equals(uri.scheme, ignoreCase = true) && !uri.path.isNullOrBlank()) {
                FileInputStream(File(uri.path!!)).use { parseChannel(it.channel) }
            } else {
                context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).use { parseChannel(it.channel) }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun parseChannel(channel: FileChannel): DsdInfo? {
        val size = channel.size()
        if (size < 28) return null
        val head = readAt(channel, 0, 16, ByteOrder.LITTLE_ENDIAN) ?: return null
        val magic = tag(head)
        if (magic == "DSD ") {
            val headerSize = head.getLong()
            if (headerSize != 28L || size < 92) return null
            val root = readAt(channel, 12, 16, ByteOrder.LITTLE_ENDIAN) ?: return null
            val fileEnd = minOf(size, root.getLong())
            val id3Offset = root.getLong()
            var channels = 0
            var rate = 0
            var samples = 0L
            var pos = 28L
            while (pos + 12 <= fileEnd) {
                val chunk = readAt(channel, pos, 12, ByteOrder.LITTLE_ENDIAN) ?: break
                val name = tag(chunk)
                val chunkSize = chunk.getLong()
                if (chunkSize < 12 || pos + chunkSize > fileEnd) break
                if (name == "fmt " && chunkSize >= 52) {
                    val fmt = readAt(channel, pos + 12, 40, ByteOrder.LITTLE_ENDIAN) ?: break
                    val fmtVer = fmt.getInt()
                    val fmtId = fmt.getInt()
                    val chType = fmt.getInt()
                    channels = fmt.getInt()
                    rate = fmt.getInt()
                    fmt.getInt() // bitsPerSample
                    samples = fmt.getLong()
                    if (fmtVer != 1 || fmtId != 0 || chType != 2 || channels != 2) return null
                    break
                }
                pos += chunkSize
            }
            if (rate <= 0 || samples <= 0) return null
            val durationMs = samples * 1000L / rate
            val tags = if (id3Offset in 92 until size) parseId3v2(channel, id3Offset, size) else emptyMap()
            return DsdInfo(
                dsdRateHz = rate,
                durationMs = durationMs,
                channels = channels,
                title = tags["TIT2"],
                artist = tags["TPE1"],
                album = tags["TALB"]
            )
        } else if (magic == "FRM8") {
            head.order(ByteOrder.BIG_ENDIAN)
            val end = minOf(size, head.getLong() + 12L)
            if (end < 16 || tag(head) != "DSD ") return null
            var rate = 0
            var channels = 0
            var dsdBytes = 0L
            var uncompressed = false
            var pos = 16L
            while (pos + 12 <= end) {
                val h = readAt(channel, pos, 12, ByteOrder.BIG_ENDIAN) ?: break
                val name = tag(h)
                val n = h.getLong()
                if (n < 0 || pos + 12 + n > end) break
                if (name == "PROP" && n >= 4) {
                    val propHead = readAt(channel, pos + 12, 4, ByteOrder.BIG_ENDIAN) ?: break
                    if (tag(propHead) == "SND ") {
                        val propEnd = pos + 12 + n
                        var q = pos + 16
                        while (q + 12 <= propEnd) {
                            val ch = readAt(channel, q, 12, ByteOrder.BIG_ENDIAN) ?: break
                            val key = tag(ch)
                            val len = ch.getLong()
                            if (len < 0 || q + 12 + len > propEnd) break
                            when {
                                key == "FS  " && len >= 4 -> rate = readAt(channel, q + 12, 4, ByteOrder.BIG_ENDIAN)?.getInt() ?: 0
                                key == "CHNL" && len >= 2 -> channels = (readAt(channel, q + 12, 2, ByteOrder.BIG_ENDIAN)?.getShort()?.toInt() ?: 0) and 0xFFFF
                                key == "CMPR" && len >= 4 -> uncompressed = readAt(channel, q + 12, 4, ByteOrder.BIG_ENDIAN)?.let(::tag) == "DSD "
                            }
                            q += 12 + len + (len and 1L)
                        }
                    }
                } else if (name == "DSD ") {
                    dsdBytes = n
                } else if (name == "DST ") {
                    return null
                }
                pos += 12 + n + (n and 1L)
            }
            if (!uncompressed || channels != 2 || rate <= 0 || dsdBytes <= 0) return null
            val samples = dsdBytes / 2L * 8L
            val durationMs = samples * 1000L / rate
            return DsdInfo(dsdRateHz = rate, durationMs = durationMs, channels = channels)
        }
        return null
    }

    private fun parseId3v2(channel: FileChannel, offset: Long, fileSize: Long): Map<String, String> {
        val result = mutableMapOf<String, String>()
        if (offset + 10 > fileSize) return result
        val header = readAt(channel, offset, 10, ByteOrder.BIG_ENDIAN) ?: return result
        val b = ByteArray(10)
        header.get(b)
        if (b[0] != 'I'.code.toByte() || b[1] != 'D'.code.toByte() || b[2] != '3'.code.toByte()) return result
        val major = b[3].toInt() and 0xFF
        if (major !in 3..4) return result
        val tagSize = syncSafeInt(b, 6)
        if (tagSize <= 0 || tagSize > 2 * 1024 * 1024 || offset + 10 + tagSize > fileSize) return result
        val data = ByteArray(tagSize)
        val buf = ByteBuffer.wrap(data)
        channel.position(offset + 10)
        while (buf.hasRemaining()) {
            if (channel.read(buf) < 0) return result
        }
        var p = 0
        while (p + 10 <= data.size) {
            if (data[p].toInt() == 0) break
            val frameId = String(data, p, 4, Charsets.US_ASCII)
            val frameSize = if (major == 4) syncSafeInt(data, p + 4) else bigInt(data, p + 4)
            p += 10
            if (frameSize <= 0 || p + frameSize > data.size) break
            if (frameId == "TIT2" || frameId == "TPE1" || frameId == "TALB") {
                decodeId3Text(data, p, frameSize)?.takeIf { it.isNotBlank() }?.let { result[frameId] = it }
            }
            p += frameSize
        }
        return result
    }

    private fun decodeId3Text(data: ByteArray, start: Int, len: Int): String? {
        if (len <= 1) return null
        val enc = data[start].toInt() and 0xFF
        val payload = data.copyOfRange(start + 1, start + len)
        val charset: Charset = when (enc) {
            0 -> Charsets.ISO_8859_1
            1 -> Charsets.UTF_16
            2 -> Charsets.UTF_16BE
            3 -> Charsets.UTF_8
            else -> Charsets.UTF_8
        }
        return String(payload, charset).trim { it == '\u0000' || it.isWhitespace() }
    }

    private fun syncSafeInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or
        ((b[o + 1].toInt() and 0x7F) shl 14) or
        ((b[o + 2].toInt() and 0x7F) shl 7) or
        (b[o + 3].toInt() and 0x7F)

    private fun bigInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
        ((b[o + 1].toInt() and 0xFF) shl 16) or
        ((b[o + 2].toInt() and 0xFF) shl 8) or
        (b[o + 3].toInt() and 0xFF)

    private fun readAt(channel: FileChannel, at: Long, len: Int, order: ByteOrder): ByteBuffer? {
        if (at < 0 || at + len > channel.size()) return null
        val buf = ByteBuffer.allocate(len).order(order)
        channel.position(at)
        while (buf.hasRemaining()) {
            if (channel.read(buf) < 0) return null
        }
        buf.flip()
        return buf
    }

    private fun tag(buf: ByteBuffer): String {
        val bytes = ByteArray(4)
        buf.get(bytes)
        return String(bytes, Charsets.US_ASCII)
    }
}
