package com.yang.player.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.yang.player.data.YangWrappedSummary
import com.yang.player.data.formatWrappedTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object YangWrappedShareCard {
    private const val WIDTH = 1080
    private const val HEIGHT = 1920

    suspend fun share(
        context: Context,
        summary: YangWrappedSummary,
        accentArgb: Int
    ): Boolean = withContext(Dispatchers.IO) {
        val art = loadArtworkBitmap(context, summary.topTrack?.song?.artworkUri ?: summary.topArtist?.artworkUri)
        val bitmap = renderBitmap(summary, accentArgb, art)

        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        dir.listFiles()?.filter {
            it.name.startsWith("yang_wrapped_") && System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60 * 1000L
        }?.forEach { it.delete() }

        val file = File(dir, "yang_wrapped_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(
                Intent.EXTRA_TEXT,
                "Mi Yang Wrapped ${summary.yearLabel}: ${formatWrappedTime(summary.totalMs)} escuchados · ${summary.personaTitle}"
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Compartir tu Yang Wrapped").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        withContext(Dispatchers.Main) {
            context.startActivity(chooser)
        }
        true
    }

    private suspend fun loadArtworkBitmap(context: Context, artworkUri: String?): Bitmap? {
        if (artworkUri.isNullOrBlank()) return null
        return runCatching {
            val loader = ImageLoader(context)
            val request = ImageRequest.Builder(context)
                .data(artworkUri)
                .size(512, 512)
                .allowHardware(false)
                .build()
            val result = loader.execute(request) as? SuccessResult ?: return null
            (result.drawable as? BitmapDrawable)?.bitmap
        }.getOrNull()
    }

    private fun renderBitmap(
        summary: YangWrappedSummary,
        accentArgb: Int,
        artwork: Bitmap?
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val darkTop = ColorUtils.blendARGB(Color.parseColor("#0A0B0F"), accentArgb, 0.44f)
        val darkMid = Color.parseColor("#0F1118")
        val darkBottom = ColorUtils.blendARGB(Color.parseColor("#06070A"), accentArgb, 0.22f)
        canvas.drawRect(
            0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                    intArrayOf(darkTop, darkMid, darkBottom),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
        )

        // Ambient glow orbs
        canvas.drawCircle(
            WIDTH * 0.22f, HEIGHT * 0.18f, 620f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    WIDTH * 0.22f, HEIGHT * 0.18f, 620f,
                    intArrayOf(ColorUtils.setAlphaComponent(accentArgb, 95), Color.TRANSPARENT),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
        )
        canvas.drawCircle(
            WIDTH * 0.82f, HEIGHT * 0.78f, 520f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    WIDTH * 0.82f, HEIGHT * 0.78f, 520f,
                    intArrayOf(ColorUtils.setAlphaComponent(accentArgb, 60), Color.TRANSPARENT),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
        )

        val pad = 72f
        val frameRect = RectF(pad, pad, WIDTH - pad, HEIGHT - pad)
        canvas.drawRoundRect(
            frameRect, 48f, 48f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = ColorUtils.setAlphaComponent(Color.WHITE, 40)
            }
        )

        val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentArgb
            textSize = 30f
            letterSpacing = 0.18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 76f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 190)
            textSize = 34f
        }
        val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 16)
        }
        val cardBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = ColorUtils.setAlphaComponent(Color.WHITE, 28)
        }

        var y = 165f
        canvas.drawText("YANG WRAPPED ${summary.yearLabel}", 124f, y, labelPaint)

        y += 100f
        canvas.drawText(formatWrappedTime(summary.totalMs), 124f, y, titlePaint)
        y += 52f
        canvas.drawText(
            "${summary.totalPlays} reproducciones · ${summary.uniqueTracks} canciones · ${summary.favoriteSource.label}",
            124f, y, subPaint
        )

        // Persona chip
        y += 48f
        val chipText = summary.personaTitle + (summary.avgBpm?.let { " · $it BPM prom." } ?: "")
        val chipPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val chipW = chipPaint.measureText(chipText) + 64f
        val chipRect = RectF(124f, y, 124f + chipW, y + 66f)
        canvas.drawRoundRect(
            chipRect, 33f, 33f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ColorUtils.setAlphaComponent(accentArgb, 75) }
        )
        canvas.drawRoundRect(
            chipRect, 33f, 33f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f
                color = ColorUtils.setAlphaComponent(accentArgb, 160)
            }
        )
        canvas.drawText(chipText, 156f, y + 44f, chipPaint)

        // Artwork hero box
        y += 116f
        val artSize = 420f
        val artRect = RectF((WIDTH - artSize) / 2f, y, (WIDTH + artSize) / 2f, y + artSize)
        val artClip = Path().apply { addRoundRect(artRect, 44f, 44f, Path.Direction.CW) }
        canvas.save()
        canvas.clipPath(artClip)
        if (artwork != null) {
            canvas.drawBitmap(artwork, null, artRect, Paint(Paint.FILTER_BITMAP_FLAG))
        } else {
            canvas.drawRect(artRect, Paint().apply { color = ColorUtils.setAlphaComponent(accentArgb, 90) })
        }
        canvas.restore()
        canvas.drawRoundRect(artRect, 44f, 44f, cardBorder)

        // Top Artist card
        y += artSize + 64f
        val artistCard = RectF(124f, y, WIDTH - 124f, y + 150f)
        canvas.drawRoundRect(artistCard, 28f, 28f, cardFill)
        canvas.drawRoundRect(artistCard, 28f, 28f, cardBorder)
        canvas.drawText("ARTISTA #1", 164f, y + 52f, labelPaint.apply { textSize = 24f })
        val artistName = TextUtils.ellipsize(
            summary.topArtist?.name ?: "Tu música",
            TextPaint(titlePaint).apply { textSize = 44f },
            WIDTH - 328f,
            TextUtils.TruncateAt.END
        ).toString()
        canvas.drawText(artistName, 164f, y + 112f, TextPaint(titlePaint).apply { textSize = 44f })

        // Top 5 songs
        y += 206f
        canvas.drawText("TOP CANCIONES", 124f, y, labelPaint.apply { textSize = 24f })
        y += 30f
        val rowTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val rowSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 155)
            textSize = 25f
        }
        val numPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentArgb
            textSize = 38f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        summary.topTracks.take(5).forEachIndexed { idx, track ->
            val top = y + idx * 108f
            val rowRect = RectF(124f, top, WIDTH - 124f, top + 92f)
            canvas.drawRoundRect(rowRect, 22f, 22f, cardFill)
            canvas.drawText("${idx + 1}", 156f, top + 60f, numPaint)
            val tName = TextUtils.ellipsize(track.song.title, rowTitlePaint, WIDTH - 390f, TextUtils.TruncateAt.END).toString()
            val aName = TextUtils.ellipsize(
                "${track.song.artist} · ${track.plays} plays",
                rowSubPaint, WIDTH - 390f, TextUtils.TruncateAt.END
            ).toString()
            canvas.drawText(tName, 214f, top + 44f, rowTitlePaint)
            canvas.drawText(aName, 214f, top + 76f, rowSubPaint)
        }

        // Footer
        val footerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 145)
            textSize = 28f
            letterSpacing = 0.08f
        }
        canvas.drawText("Yang Player · Hi-Fi Audio", 124f, HEIGHT - 124f, footerPaint)

        return bitmap
    }
}
