package com.cyber6.client

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Custom Canvas-drawn icons (v0.3.1).
 *
 * The v0.3 build used unicode glyphs for several icons; on the user's
 * device the power symbol "⏻" (U+23FB) rendered as a tofu box in the
 * centre of the connect button, and ↻ / ⧉ could not be trusted either.
 * These views draw the same symbols with Paint strokes instead — no
 * font glyphs, so they render identically on every device.
 */

/** Classic power symbol: ~280° arc open at the top + vertical stem. */
class PowerIconView(ctx: Context) : View(ctx) {

    /** Brighter / thicker stroke while connecting or connected. */
    var active: Boolean = false
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    init {
        isClickable = false
        isFocusable = false
        contentDescription = "Power"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        paint.color = if (active) Ui.NEON_SOFT else Ui.NEON
        paint.strokeWidth = (if (active) 5f else 4.5f) * density

        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) * 0.32f

        // Arc: gap of 80° centred at the top (top = -90° in canvas
        // angles, 0° at 3 o'clock, clockwise positive). Start at -50°,
        // sweep 280° clockwise, ending at -130°.
        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, -50f, 280f, false, paint)

        // Vertical stem: from just above the arc's top down to centre.
        canvas.drawLine(cx, cy - r * 1.30f, cx, cy - r * 0.10f, paint)
    }
}

/** Circular-arrow (refresh / update) icon, drawn. Replaces "↻". */
class RefreshIconView(ctx: Context) : View(ctx) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Ui.NEON
    }

    init {
        // Same outline treatment the old Button got from Ui.styleOutline.
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = Ui.dp(ctx, 14).toFloat()
            setColor(Ui.CARD)
            setStroke(Ui.dp(ctx, 1), Ui.NEON)
        }
        contentDescription = "Update"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        paint.strokeWidth = 2.2f * density

        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) * 0.30f

        // Arc with a gap at the top: start -20°, sweep 300° clockwise,
        // ending at -80° (near the top) where the arrowhead sits.
        val oval = RectF(cx - r, cy - r, cx + r, cy + r)
        canvas.drawArc(oval, -20f, 300f, false, paint)

        // Arrowhead at the arc's end. End angle -80°; for clockwise
        // motion the tangent there points at -80° + 90° = 10°.
        val endRad = Math.toRadians(-80.0)
        val tipX = cx + (r * cos(endRad)).toFloat()
        val tipY = cy + (r * sin(endRad)).toFloat()
        val tangent = Math.toRadians(10.0)
        val headLen = r * 0.62f
        for (spreadDeg in listOf(150.0, 210.0)) {
            val a = tangent + Math.toRadians(spreadDeg)
            canvas.drawLine(
                tipX, tipY,
                tipX + (headLen * cos(a)).toFloat(),
                tipY + (headLen * sin(a)).toFloat(),
                paint
            )
        }
    }
}

/** Two overlapping rectangles (copy) icon, drawn. Replaces "⧉". */
class CopyIconView(ctx: Context) : View(ctx) {

    /**
     * v1.3.4: copy feedback — while true the view draws a green
     * check instead of the copy glyph (ProfileDetailActivity
     * flips it on for ~1.2 s after a tap copies the row's value,
     * with a small scale pulse on the view itself).
     */
    var checked: Boolean = false
        set(value) { field = value; invalidate() }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Ui.TEXT_MUTED
    }
    private val checkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Ui.GOOD
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Ui.CARD
    }

    init {
        isClickable = false
        isFocusable = false
        contentDescription = "Copy"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        if (checked) {
            // v1.3.4: the "copied" check — two strokes, same
            // visual weight family as the copy glyph.
            checkPaint.strokeWidth = 2.2f * density
            canvas.drawLine(w * 0.20f, h * 0.54f, w * 0.42f, h * 0.74f, checkPaint)
            canvas.drawLine(w * 0.42f, h * 0.74f, w * 0.82f, h * 0.28f, checkPaint)
            return
        }
        strokePaint.strokeWidth = 1.6f * density
        val rad = 2f * density

        // Back rectangle (upper right).
        val back = RectF(w * 0.36f, h * 0.06f, w * 0.94f, h * 0.64f)
        canvas.drawRoundRect(back, rad, rad, strokePaint)

        // Front rectangle (lower left), filled so it occludes the back
        // rectangle's corner, then stroked.
        val front = RectF(w * 0.06f, h * 0.36f, w * 0.64f, h * 0.94f)
        canvas.drawRoundRect(front, rad, rad, fillPaint)
        canvas.drawRoundRect(front, rad, rad, strokePaint)
    }
}

/**
 * v3.0.8: pushpin for pinning a config card, drawn (no glyph
 * trust). v3.0.9: the first drawing (head bar + trapezoid body,
 * tilted) read as a funnel on the user's phone, so this is the
 * classic Material "push_pin" silhouette instead — flat top,
 * shoulders flaring to a collar, straight needle — drawn small
 * (~19 dp) and upright. [pinned] = filled neon; unpinned =
 * muted outline. The view itself is the touch target — callers
 * size it generously (>= 40 dp wide) while the drawn pin stays
 * small.
 */
class PinIconView(ctx: Context) : View(ctx) {

    var pinned: Boolean = false
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density
        // Drawn pin ~19 dp, centred; the touch area is the
        // whole view.
        val size = min(min(width, height).toFloat(), 19f * density)
        val left = (width - size) / 2f
        val top = (height - size) / 2f
        val u = size / 24f // Material push_pin is a 24-unit grid
        fun x(v: Float) = left + v * u
        fun y(v: Float) = top + v * u
        // Material push_pin path (24x24), drawn with lines and
        // quadratic corners so no path-parser is needed.
        val path = android.graphics.Path().apply {
            moveTo(x(16f), y(9f))
            lineTo(x(16f), y(4f))
            lineTo(x(17f), y(4f))
            quadTo(x(18f), y(4f), x(18f), y(3f))
            quadTo(x(18f), y(2f), x(17f), y(2f))
            lineTo(x(7f), y(2f))
            quadTo(x(6f), y(2f), x(6f), y(3f))
            quadTo(x(6f), y(4f), x(7f), y(4f))
            lineTo(x(8f), y(4f))
            lineTo(x(8f), y(9f))
            quadTo(x(8f), y(11f), x(6f), y(12f))
            lineTo(x(4f), y(12f))
            lineTo(x(4f), y(14f))
            lineTo(x(11f), y(14f))
            lineTo(x(11f), y(21f))
            quadTo(x(11f), y(22f), x(12f), y(22f))
            quadTo(x(13f), y(22f), x(13f), y(21f))
            lineTo(x(13f), y(14f))
            lineTo(x(20f), y(14f))
            lineTo(x(20f), y(12f))
            lineTo(x(18f), y(12f))
            quadTo(x(16f), y(11f), x(16f), y(9f))
            close()
        }
        paint.color = if (pinned) Ui.NEON else Ui.TEXT_MUTED
        paint.style = if (pinned) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = 1.5f * density
        canvas.drawPath(path, paint)
    }
}
