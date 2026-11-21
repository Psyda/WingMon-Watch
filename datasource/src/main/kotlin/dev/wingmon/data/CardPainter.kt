package dev.wingmon.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Draws the face's cards as images in the display's current theme, in the same
 * style as the WingMon's home page: a card, a small spaced-out label, a
 * line of text. Sizes are in the face's 450x450 canvas units.
 */
class CardPainter(context: Context, private val theme: Theme) {

    private val scale = context.resources.displayMetrics.widthPixels / 450f

    private val base: Typeface = when (theme.font) {
        "mono" -> Typeface.MONOSPACE
        "serif" -> Typeface.SERIF
        else -> Typeface.create("sans-serif", Typeface.NORMAL)
    }

    // Everything is a step heavier than on the display: watch text is small and read at a glance.
    private val regular: Typeface = Typeface.create(base, 500, false)
    private val bold: Typeface = Typeface.create(base, 700, false)

    private fun paint(color: Int, size: Float, strong: Boolean = false, spacing: Float = 0f) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = if (strong) bold else regular
            letterSpacing = spacing
        }

    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    private fun icon(w: Int, h: Int, draw: Canvas.() -> Unit): Icon {
        val bitmap = Bitmap.createBitmap((w * scale).roundToInt(), (h * scale).roundToInt(), Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply { scale(scale, scale) }.draw()
        return Icon.createWithBitmap(bitmap)
    }

    /** The theme's card: filled, with its border when the theme has one. */
    private fun Canvas.card(w: Float, h: Float, round: Float = theme.radius * 1.6f) {
        val r = min(round, h / 2)
        val box = RectF(1f, 1f, w - 1f, h - 1f)
        drawRoundRect(box, r, r, fill(theme.card))
        if (Color.alpha(theme.border) > 0) {
            drawRoundRect(box, r, r, fill(theme.border).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f })
        }
    }

    /** One line of text: shrunk a little if that makes it fit, cut with an ellipsis if not. */
    private fun Canvas.line(value: String, x: Float, baseline: Float, maxWidth: Float, paint: TextPaint) {
        val width = paint.measureText(value)
        if (width > maxWidth) paint.textSize *= (maxWidth / width).coerceAtLeast(0.75f)
        drawText(TextUtils.ellipsize(value, paint, maxWidth, TextUtils.TruncateAt.END).toString(), x, baseline, paint)
    }

    // Card sizes below match the slots in tools/gen-face.js.

    /** "● Claude · working", the dot colored by state. */
    fun claude(state: String): Icon = icon(196, 38) {
        card(196f, 38f, round = theme.radius * 2)
        val dot = when (state) {
            "working" -> theme.accent
            "waiting" -> theme.warn
            "done" -> theme.ok
            else -> theme.muted
        }
        drawCircle(22f, 19f, 7f, fill(dot))
        line("Claude · $state", 37f, 26f, 148f, paint(theme.text, 20f, strong = true))
    }

    fun event(whenText: String, title: String): Icon = icon(224, 56) {
        card(224f, 56f)
        line(whenText.uppercase(), 11f, 21f, 202f, paint(theme.accent, 16f, strong = true, spacing = 0.06f))
        line(title, 11f, 46f, 202f, paint(theme.text, 23f, strong = true))
    }

    fun task(label: String, task: String, done: Int, total: Int): Icon = icon(402, 64) {
        card(402f, 64f)
        line(label.uppercase(), 16f, 21f, 370f, paint(theme.muted, 15f, strong = true, spacing = 0.08f))
        line(task, 16f, 48f, 370f, paint(theme.text, 27f, strong = true))
        // Progress, like the display's bars
        drawRoundRect(RectF(16f, 55f, 386f, 59f), 2f, 2f, fill(theme.line))
        if (total > 0 && done > 0) drawRoundRect(RectF(16f, 55f, 16f + 370f * done / total, 59f), 2f, 2f, fill(theme.accent))
    }

    /** Round accent button showing what a tap will do: pause while playing, play while paused. */
    fun playButton(playing: Boolean): Icon = icon(62, 62) {
        val r = min(theme.radius * 3, 30f)
        drawRoundRect(RectF(1f, 1f, 61f, 61f), r, r, fill(theme.accent))
        val glyph = fill(theme.onAccent)
        if (playing) {
            drawRect(20f, 18f, 27f, 44f, glyph)
            drawRect(35f, 18f, 42f, 44f, glyph)
        } else {
            drawPath(Path().apply { moveTo(23f, 16f); lineTo(46f, 31f); lineTo(23f, 46f); close() }, glyph)
        }
    }

    fun nowPlaying(title: String, sub: String): Icon = icon(248, 62) {
        card(248f, 62f)
        line(title, 13f, 27f, 222f, paint(theme.text, 24f, strong = true))
        line(sub, 13f, 51f, 222f, paint(theme.muted, 18f))
    }

    /** Outlined pill naming the player the watch follows. */
    fun switchPill(label: String): Icon = icon(180, 38) {
        val r = min(theme.radius * 2, 18f)
        drawRoundRect(
            RectF(1.5f, 1.5f, 178.5f, 36.5f), r, r,
            fill(theme.accent).apply { style = Paint.Style.STROKE; strokeWidth = 2f },
        )
        line(label, 90f, 26f, 156f, paint(theme.accent, 19f, strong = true).apply { textAlign = Paint.Align.CENTER })
    }
}
