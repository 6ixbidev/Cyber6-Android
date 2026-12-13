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
