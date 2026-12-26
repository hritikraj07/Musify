package com.musify.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.core.content.FileProvider
import com.musify.domain.analytics.ListeningSummary
import java.io.File

/**
 * Renders an honest 1080×1920 PNG summary card of real listening statistics using
 * Musify's unified slate/coral palette and hands it to Android's share sheet via FileProvider.
 */
object WrappedCardSharer {

    fun shareSummaryCard(context: Context, summary: ListeningSummary) {
        val width = 1080
        val height = 1920
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(
                    Color.parseColor("#282828"),
                    Color.parseColor("#121212"),
                    Color.parseColor("#0A0A0A")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val accent = Color.parseColor("#ED5564")
        val primaryText = Color.parseColor("#FFFFFF")
        val secondaryText = Color.parseColor("#B3B3B3")
        val cardFill = Color.parseColor("#1E1E1E")
        val borderColor = Color.parseColor("#333333")

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cardFill
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderColor
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        val eyebrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 36f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            letterSpacing = 0.08f
        }
        val bigValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 112f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val sectionTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accent
            textSize = 32f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = primaryText
            textSize = 44f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = secondaryText
            textSize = 34f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        // Top accent bar & brand header
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        canvas.drawRoundRect(RectF(84f, 110f, 220f, 124f), 7f, 7f, barPaint)
        canvas.drawText("MUSIFY WRAPPED · ${summary.rangeLabel.uppercase()}", 84f, 196f, eyebrowPaint)

        // Hero listening total
        val mins = summary.totalListenMs / 60_000L
        canvas.drawText("$mins min", 84f, 360f, bigValuePaint)
        canvas.drawText(
            "${summary.totalPlays} plays · ${summary.uniqueTracks} tracks · ${summary.uniqueArtists} artists",
            84f,
            430f,
            subPaint
        )

        fun drawCard(top: Float, bottom: Float, label: String, main: String, detail: String) {
            val rect = RectF(84f, top, (width - 84).toFloat(), bottom)
            canvas.drawRoundRect(rect, 36f, 36f, cardPaint)
            canvas.drawRoundRect(rect, 36f, 36f, strokePaint)
            canvas.drawText(label, 132f, top + 74f, sectionTitlePaint)
            val ellipsizedMain = TextUtils.ellipsize(main, bodyPaint, width - 264f, TextUtils.TruncateAt.END).toString()
            canvas.drawText(ellipsizedMain, 132f, top + 146f, bodyPaint)
            val ellipsizedDetail = TextUtils.ellipsize(detail, subPaint, width - 264f, TextUtils.TruncateAt.END).toString()
            canvas.drawText(ellipsizedDetail, 132f, top + 206f, subPaint)
        }

        val topTrack = summary.topTracks.firstOrNull()
        drawCard(
            520f,
            780f,
            "#1 TRACK",
            topTrack?.title ?: "Keep listening",
            topTrack?.let { "${it.subtitle.orEmpty()} · ${it.playCount} plays" } ?: "Not enough data yet"
        )

        val topArtist = summary.topArtists.firstOrNull()
        drawCard(
            820f,
            1080f,
            "#1 ARTIST",
            topArtist?.title ?: "Keep exploring",
            topArtist?.let { "${it.playCount} plays · ${it.totalListenMs / 60_000L} min" } ?: "Not enough data yet"
        )

        drawCard(
            1120f,
            1380f,
            "LISTENING RHYTHM",
            "${summary.longestStreakDays}-day streak",
            buildString {
                summary.peakTimeOfDayLabel?.let { append("Peak: $it · ") }
                append("${summary.activeDays} active days · ${summary.replayCount} replays")
            }
        )

        drawCard(
            1420f,
            1680f,
            "LISTENING STYLE",
            summary.personalityTitle ?: "Still learning your taste",
            summary.personalityDetail ?: "Play at least 3 songs in this range"
        )

        canvas.drawText("Generated on-device from real Musify listening events", 84f, 1810f, subPaint)

        val sharedDir = File(context.cacheDir, "shared").apply { mkdirs() }
        val outFile = File(sharedDir, "musify_wrapped_${System.currentTimeMillis()}.png")
        // Clean up older generated cards so cache never grows unbounded
        sharedDir.listFiles()
            ?.filter { it.name.startsWith("musify_wrapped_") && it.name != outFile.name }
            ?.forEach { runCatching { it.delete() } }

        outFile.outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        bitmap.recycle()

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(
                Intent.EXTRA_TEXT,
                "My Musify Wrapped (${summary.rangeLabel}): $mins min across ${summary.totalPlays} plays"
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            context.startActivity(Intent.createChooser(shareIntent, "Share Wrapped card"))
        }
    }
}
