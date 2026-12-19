package com.yang.player.ui.components

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.yang.player.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

object LyricsShareCard {
    private const val WIDTH = 1080
    private const val HEIGHT = 1350

    suspend fun share(
        context: Context,
        song: Song,
        lines: List<String>,
        accentArgb: Int
    ): Boolean = withContext(Dispatchers.IO) {
        val cleaned = lines.map { it.trim() }.filter { it.isNotBlank() }.take(5)
        if (cleaned.isEmpty()) return@withContext false

        val artwork = loadArtworkBitmap(context, song.artworkUri)
        val bitmap = renderBitmap(song, cleaned, accentArgb, artwork)

        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        // Clean old cards to keep cache tidy.
        dir.listFiles()?.filter { it.name.startsWith("yang_lyric_") && System.currentTimeMillis() - it.lastModified() > 24 * 60 * 60 * 1000L }
            ?.forEach { it.delete() }
        val file = File(dir, "yang_lyric_${System.currentTimeMillis()}.png")
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "\"${cleaned.joinToString(" / ")}\" — ${song.title}, ${song.artist}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "Compartir tarjeta de letra").apply {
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
                .size(256, 256)
                .allowHardware(false)
                .build()
            val result = loader.execute(request) as? SuccessResult ?: return null
            (result.drawable as? BitmapDrawable)?.bitmap
        }.getOrNull()
    }

    private fun renderBitmap(
        song: Song,
        lines: List<String>,
        accentArgb: Int,
        artwork: Bitmap?
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val darkTop = ColorUtils.blendARGB(Color.parseColor("#0B0C10"), accentArgb, 0.38f)
        val darkBottom = ColorUtils.blendARGB(Color.parseColor("#050608"), accentArgb, 0.14f)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, WIDTH * 0.85f, HEIGHT.toFloat(),
                intArrayOf(darkTop, Color.parseColor("#11131A"), darkBottom),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), bgPaint)

        // Subtle decorative glow orb behind lyrics
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                WIDTH * 0.25f, HEIGHT * 0.24f, 540f,
                intArrayOf(ColorUtils.setAlphaComponent(accentArgb, 75), Color.TRANSPARENT),
                null,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(WIDTH * 0.25f, HEIGHT * 0.24f, 540f, glowPaint)

        // Outer subtle frame
        val pad = 64f
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = ColorUtils.setAlphaComponent(Color.WHITE, 28)
        }
        canvas.drawRoundRect(RectF(pad, pad, WIDTH - pad, HEIGHT - pad), 44f, 44f, framePaint)

        val innerX = 112f
        val maxTextWidth = (WIDTH - innerX * 2).toInt()

        // Top artwork + song badge
        val artSize = 156f
        val artRect = RectF(innerX, 128f, innerX + artSize, 128f + artSize)
        val clipPath = Path().apply { addRoundRect(artRect, 28f, 28f, Path.Direction.CW) }
        if (artwork != null && !artwork.isRecycled) {
            canvas.save()
            canvas.clipPath(clipPath)
            canvas.drawBitmap(artwork, null, artRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
        } else {
            val placeholder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ColorUtils.setAlphaComponent(accentArgb, 110)
            }
            canvas.drawRoundRect(artRect, 28f, 28f, placeholder)
            val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 72f
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            canvas.drawText("♪", artRect.centerX(), artRect.centerY() + 24f, notePaint)
        }

        val metaX = innerX + artSize + 36f
        val metaMaxW = (WIDTH - innerX - metaX).toInt().coerceAtLeast(100)
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 38f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val titleLayout = StaticLayout.Builder.obtain(song.title, 0, song.title.length, titlePaint, metaMaxW)
            .setMaxLines(2)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.translate(metaX, 148f)
        titleLayout.draw(canvas)
        canvas.restore()

        val artistPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 185)
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        val artistLayout = StaticLayout.Builder.obtain(song.artist, 0, song.artist.length, artistPaint, metaMaxW)
            .setMaxLines(1)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.translate(metaX, 148f + titleLayout.height + 10f)
        artistLayout.draw(canvas)
        canvas.restore()

        // Bold lyrics body
        val joined = lines.joinToString("\n")
        val lyricTextSize = when {
            joined.length > 220 -> 44f
            joined.length > 140 -> 52f
            joined.length > 80 -> 60f
            else -> 68f
        }
        val lyricPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = lyricTextSize
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val lyricLayout = StaticLayout.Builder.obtain(joined, 0, joined.length, lyricPaint, maxTextWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(16f, 1.08f)
            .setMaxLines(12)
            .setEllipsize(android.text.TextUtils.TruncateAt.END)
            .build()

        val bodyTop = 370f
        val bodyBottom = 1090f
        val bodyY = bodyTop + ((bodyBottom - bodyTop - lyricLayout.height) / 2f).coerceAtLeast(0f)
        canvas.save()
        canvas.translate(innerX, bodyY)
        lyricLayout.draw(canvas)
        canvas.restore()

        // Accent divider + footer
        val dividerY = 1148f
        val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(accentArgb, 220)
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
        }
        canvas.drawLine(innerX, dividerY, innerX + 120f, dividerY, dividerPaint)

        val faintDivider = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 40)
            strokeWidth = 2f
        }
        canvas.drawLine(innerX + 140f, dividerY, WIDTH - innerX, dividerY, faintDivider)

        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("YANG PLAYER", innerX, 1216f, brandPaint)

        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(Color.WHITE, 145)
            textSize = 26f
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText(song.album.takeIf { it.isNotBlank() && !it.equals("<unknown>", true) } ?: "Letras", WIDTH - innerX, 1216f, subPaint)

        return bitmap
    }
}
