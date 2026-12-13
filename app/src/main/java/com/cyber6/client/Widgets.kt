package com.cyber6.client

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Cyber6 v0.8 — drawn widgets for the design build. Everything is
 * Canvas + framework animators (no libraries, no blur renders):
 *
 *  - [ConnectButtonView]: the hero connect button — concentric
 *    glowing gradient rings around a dark disc, power glyph + label
 *    inside, a slowly rotating sweep highlight, sonar rings while
 *    connecting, a bright rotating chase arc while connecting
 *    (v0.9.11), and animated state-colour transitions
 *    (blue idle / green connected / red failed — see Ui).
 *  - [ParticleWaveView]: the particle-dot wave along the bottom
 *    edge (dots precomputed once per size — static draw, cheap).
 *  - [LogoView]: the Cyber6 logo — black rounded square + the shared
 *    launcher vector mark (v0.9.5 neon-tube C+6 monogram).
 *  - [GlyphView]: stroke-drawn icons (hamburger is [GlyphView.HAMBURGER],
 *    import/drawer/info icons, back arrow) — no font glyphs, so
 *    nothing can render as a tofu box.
 */

/** The big circular hero connect button. */
class ConnectButtonView(ctx: Context) : View(ctx) {

    enum class Mode { IDLE, CONNECTING, CONNECTED, ERROR }

    var mode: Mode = Mode.IDLE
        set(value) {
            if (field == value) return
            field = value
            updateAnimators()
            invalidate()
        }

    /** The label drawn under the power glyph (CONNECT / DISCONNECT / …). */
    var label: String = ""
        set(value) { field = value; invalidate() }

    private var accent: Int = Ui.NEON
    private var accentAnimator: ValueAnimator? = null

    /** Animate the ring/glow colour to [color] (state transitions). */
    fun setAccent(color: Int, animate: Boolean = false) {
        accentAnimator?.cancel()
        if (!animate || accent == color) {
            accent = color
            invalidate()
            return
        }
        accentAnimator = ValueAnimator.ofArgb(accent, color).apply {
            duration = 450
            addUpdateListener { accent = it.animatedValue as Int; invalidate() }
            start()
        }
    }

    fun currentAccent(): Int = accent

    /**
     * v1.3.4: the main ring gradient's far end — the accent
     * blended 65% toward the palette turquoise ([Ui.TURQ]).
     */
    private fun gradientEnd(color: Int): Int {
        val t = Ui.TURQ
        fun mix(a: Int, b: Int) = (a + (b - a) * 0.65f).toInt()
        return Color.argb(
            255,
            mix(Color.red(color), Color.red(t)),
            mix(Color.green(color), Color.green(t)),
            mix(Color.blue(color), Color.blue(t))
        )
    }

    private var sweepAngle = 0f
    private var sonarPhase = 0f
    private var sweepAnimator: ValueAnimator? = null
    private var sonarAnimator: ValueAnimator? = null

    // v1.3.4: the CONNECTED pulse — a gentle wave expanding
    // around the ring (slower and fainter than the CONNECTING
    // sonar: this state is calm, not searching). One animator,
    // started/stopped with the mode like the others.
    private var pulsePhase = 0f
    private var pulseAnimator: ValueAnimator? = null

    // v0.9.11: the CONNECTING chase arc — a bright ~105° segment,
    // thicker than the main ring, rotating around it at one
    // revolution per 1100 ms. Distinct from the slow sweep (a
    // gradient highlight on the ring itself, 2400 ms while
    // connecting) and from the expanding sonar pulses.
    private var arcAngle = 0f
    private var arcAnimator: ValueAnimator? = null
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Connect"
        accent = Ui.NEON
    }

    private fun updateAnimators() {
        sweepAnimator?.cancel(); sweepAnimator = null
        sonarAnimator?.cancel(); sonarAnimator = null
        arcAnimator?.cancel(); arcAnimator = null
        pulseAnimator?.cancel(); pulseAnimator = null
        when (mode) {
            Mode.CONNECTING -> {
                sonarAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1400
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { sonarPhase = it.animatedValue as Float; invalidate() }
                    start()
                }
                // v2.1.3: no sweep while connecting (lag).
                // v0.9.11: the chase arc lives only in CONNECTING —
                // this cancel-and-restart-per-mode structure means
                // it stops the moment the mode resolves to
                // CONNECTED / ERROR / IDLE.
                arcAnimator = ValueAnimator.ofFloat(arcAngle, arcAngle + 360f).apply {
                    duration = 1100
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { arcAngle = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
            Mode.CONNECTED -> {
                startSweep(7000)
                // v1.3.4: the gentle pulse wave lives only in
                // CONNECTED (the mode setter cancels it the
                // moment the state resolves away).
                pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 2600
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { pulsePhase = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
            else -> Unit
        }
    }

    private fun startSweep(durationMs: Long) {
        sweepAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = durationMs
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener { sweepAngle = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        sweepAnimator?.cancel()
        sonarAnimator?.cancel()
        arcAnimator?.cancel()
        accentAnimator?.cancel()
        pulseAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Detach cancels the sweep/sonar animators and the mode
        // setter early-returns when the mode is unchanged, so
        // restart them on every attach — otherwise a
        // connected/connecting button could come back frozen if
        // the view was ever detached and re-attached.
        updateAnimators()
    }

    // Press feedback: a small scale dip (framework animator only).
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.965f).scaleY(0.965f)
                .setDuration(110).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                animate().scaleX(1f).scaleY(1f).setDuration(160).start()
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val rOut = min(width, height) / 2f - 10f * d // room for sonar + glow

        // --- v2.1.6: thick glass-neon band (reference video) ---
        val rBand = rOut - 22f * d
        // Outer glow (soft green halo when connected).
        ringPaint.shader = null
        ringPaint.color = if (accent == Ui.STATE_GREEN) Ui.STATE_GREEN_SOFT else accent
        ringPaint.alpha = 30
        ringPaint.strokeWidth = 38f * d
        canvas.drawCircle(cx, cy, rBand, ringPaint)
        // Glass band body.
        ringPaint.color = accent
        ringPaint.alpha = 95
        ringPaint.strokeWidth = 26f * d
        canvas.drawCircle(cx, cy, rBand, ringPaint)
        // Bright neon core inside the band.
        ringPaint.alpha = 255
        ringPaint.strokeWidth = 5f * d
        canvas.drawCircle(cx, cy, rBand - 6f * d, ringPaint)
        // Thin outer + inner edge lines.
        ringPaint.alpha = 130
        ringPaint.strokeWidth = 1.6f * d
        canvas.drawCircle(cx, cy, rBand + 15f * d, ringPaint)
        canvas.drawCircle(cx, cy, rBand - 15f * d, ringPaint)
        // v2.1.7: our own connecting animation — bright
        // 105-degree chase arc with a white-hot tip.
        if (mode == Mode.CONNECTING) {
            val rArc = rBand - 6f * d
            val arcRect = RectF(cx - rArc, cy - rArc, cx + rArc, cy + rArc)
            arcPaint.color = accent
            arcPaint.alpha = 255
            arcPaint.strokeWidth = 8f * d
            canvas.save()
            canvas.rotate(arcAngle, cx, cy)
            canvas.drawArc(arcRect, -90f, 105f, false, arcPaint)
            arcPaint.color = Color.WHITE
            canvas.drawArc(arcRect, -90f + 105f - 16f, 16f, false, arcPaint)
            canvas.restore()
        }

        // --- inner disc ---
        val rDisc = rOut - 40f * d
        // v2.1.3: neon-glass disc — radial sheen from the
        // upper-left, accent-tinted edge.
        fillPaint.shader = RadialGradient(
            cx - rDisc * 0.35f, cy - rDisc * 0.4f, rDisc * 1.5f,
            intArrayOf(
                Color.argb(70, Color.red(accent), Color.green(accent), Color.blue(accent)),
                Ui.DISC_FILL,
                Color.argb(46, Color.red(accent), Color.green(accent), Color.blue(accent))
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, rDisc, fillPaint)
        fillPaint.shader = null
        ringPaint.color = Ui.CARD_BORDER
        ringPaint.alpha = 255
        ringPaint.strokeWidth = 1f * d
        canvas.drawCircle(cx, cy, rDisc, ringPaint)

        // --- power glyph (drawn, like PowerIconView) ---
        val gr = 17f * d
        val gcy = cy - 16f * d
        glyphPaint.color = accent
        glyphPaint.strokeWidth = 4.6f * d
        val oval = RectF(cx - gr, gcy - gr, cx + gr, gcy + gr)
        canvas.drawArc(oval, -50f, 280f, false, glyphPaint)
        canvas.drawLine(cx, gcy - gr * 1.32f, cx, gcy - gr * 0.08f, glyphPaint)

        // --- label under the glyph ---
        textPaint.color = accent
        textPaint.textSize = 14.5f * d
        textPaint.letterSpacing = 0.08f
        canvas.drawText(label, cx, cy + 34f * d, textPaint)
    }
}

/** Particle-dot wave along the bottom edge (precomputed, static). */
class ParticleWaveView(ctx: Context) : View(ctx) {

    var accent: Int = Ui.NEON
        set(value) { field = value; invalidate() }

    private data class Dot(val x: Float, val y: Float, val r: Float, val a: Int)
    private var dots: List<Dot> = emptyList()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        val d = resources.displayMetrics.density
        val rnd = Random(20261203)
        val out = mutableListOf<Dot>()
        // Two sine rows of dots, denser/brighter near the baseline —
        // the dotted "wave" of particles in the reference screenshots.
        val step = 7f * d
        var x = 0f
        while (x < w) {
            for (row in 0..1) {
                val freq = if (row == 0) 0.011f else 0.017f
                val phase = if (row == 0) 0.6f else 2.4f
                val amp = (if (row == 0) 0.34f else 0.22f) * h
                val base = h * (if (row == 0) 0.72f else 0.86f)
                val y = base - (sin(x * freq + phase) * amp) -
                    rnd.nextFloat() * 3.5f * d
                val r = (0.8f + rnd.nextFloat() * (if (row == 0) 2.1f else 1.4f)) * d
                val a = if (row == 0) 90 + rnd.nextInt(150) else 50 + rnd.nextInt(110)
                out.add(Dot(x + rnd.nextFloat() * 3f * d, y, r, a))
            }
            x += step
        }
        dots = out
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cr = Color.red(accent); val cg = Color.green(accent); val cb = Color.blue(accent)
        for (dot in dots) {
            paint.color = Color.argb(dot.a, cr, cg, cb)
            canvas.drawCircle(dot.x, dot.y, dot.r, paint)
        }
    }
}

/**
 * The Cyber6 logo (v0.9.3): a pure-black rounded square carrying the
 * neon-tube C+6 monogram. The mark itself is NOT drawn here — it is
 * the shared vector drawable [R.drawable.ic_launcher_foreground],
 * the same resource the launcher adaptive icon uses, so the in-app
 * logo and the launcher icon can never drift apart.
 */
class LogoView(ctx: Context) : View(ctx) {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.BLACK
    }
    private val mark = ctx.getDrawable(R.drawable.ic_launcher_foreground)

    init {
        isClickable = false
        isFocusable = false
        contentDescription = "Cyber6"
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = min(width, height).toFloat()
        if (s <= 0f) return
        val rect = RectF(0f, 0f, s, s)
        canvas.drawRoundRect(rect, s * 0.26f, s * 0.26f, bgPaint)
        mark?.let {
            val inset = (s * 0.02f).toInt()
            it.setBounds(inset, inset, s.toInt() - inset, s.toInt() - inset)
            it.draw(canvas)
        }
    }
}

/**
 * Stroke-drawn icons for the drawer, the import sheet and the info
 * card. One view, many [kind]s — all simple Canvas strokes in a
 * single [color], so they render identically on every device and
 * follow the theme/state colour they are given.
 */
class GlyphView(ctx: Context, kind: Int) : View(ctx) {

    /** Which icon to draw (see the kind constants); changeable so one view can swap icons. */
    var kind: Int = kind
        set(value) { field = value; invalidate() }

    var color: Int = Ui.NEON
        set(value) { field = value; invalidate() }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    init {
        isClickable = false
        isFocusable = false
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val d = resources.displayMetrics.density
        val w = width.toFloat(); val h = height.toFloat()
        val u = min(w, h) // unit square
        val ox = (w - u) / 2f; val oy = (h - u) / 2f
        paint.color = color
        paint.strokeWidth = 1.9f * d
        fillPaint.color = color
        fun px(v: Float) = ox + u * v
        fun py(v: Float) = oy + u * v
        when (kind) {
            HAMBURGER -> {
                paint.strokeWidth = 2.4f * d
                for (fy in listOf(0.30f, 0.50f, 0.70f)) {
                    canvas.drawLine(px(0.16f), py(fy), px(0.84f), py(fy), paint)
                }
            }
            BACK -> {
                paint.strokeWidth = 2.4f * d
                val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
                val tipX = if (rtl) 0.66f else 0.34f
                val tailX = if (rtl) 0.34f else 0.66f
                canvas.drawLine(px(tipX), py(0.5f), px(tailX), py(0.24f), paint)
                canvas.drawLine(px(tipX), py(0.5f), px(tailX), py(0.76f), paint)
            }
            CLIPBOARD -> {
                canvas.drawRoundRect(RectF(px(0.24f), py(0.14f), px(0.76f), py(0.90f)), 3f * d, 3f * d, paint)
                canvas.drawRoundRect(RectF(px(0.38f), py(0.06f), px(0.62f), py(0.24f)), 2.5f * d, 2.5f * d, paint)
                canvas.drawLine(px(0.36f), py(0.46f), px(0.64f), py(0.46f), paint)
                canvas.drawLine(px(0.36f), py(0.64f), px(0.58f), py(0.64f), paint)
            }
            FILE -> {
                val p = Path().apply {
                    moveTo(px(0.28f), py(0.10f))
                    lineTo(px(0.58f), py(0.10f))
                    lineTo(px(0.74f), py(0.28f))
                    lineTo(px(0.74f), py(0.90f))
                    lineTo(px(0.28f), py(0.90f))
                    close()
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(px(0.58f), py(0.10f), px(0.58f), py(0.28f), paint)
                canvas.drawLine(px(0.58f), py(0.28f), px(0.74f), py(0.28f), paint)
            }
            PASTE -> {
                // chain link
                canvas.drawRoundRect(RectF(px(0.08f), py(0.34f), px(0.52f), py(0.66f)), u * 0.16f, u * 0.16f, paint)
                canvas.drawRoundRect(RectF(px(0.48f), py(0.34f), px(0.92f), py(0.66f)), u * 0.16f, u * 0.16f, paint)
                canvas.drawLine(px(0.40f), py(0.5f), px(0.60f), py(0.5f), paint)
            }
            QR -> {
                fun box(x: Float, y: Float) {
                    canvas.drawRoundRect(RectF(px(x), py(y), px(x + 0.26f), py(y + 0.26f)), 2f * d, 2f * d, paint)
                    canvas.drawCircle(px(x + 0.13f), py(y + 0.13f), 2.2f * d, fillPaint)
                }
                box(0.10f, 0.10f); box(0.64f, 0.10f); box(0.10f, 0.64f)
                canvas.drawCircle(px(0.70f), py(0.68f), 2.4f * d, fillPaint)
                canvas.drawCircle(px(0.86f), py(0.68f), 2.4f * d, fillPaint)
                canvas.drawCircle(px(0.70f), py(0.84f), 2.4f * d, fillPaint)
                canvas.drawCircle(px(0.54f), py(0.84f), 2.4f * d, fillPaint)
            }
            SUB -> {
                // RSS-style arcs + dot
                canvas.drawCircle(px(0.26f), py(0.74f), 3f * d, fillPaint)
                canvas.drawArc(RectF(px(0.22f), py(0.38f), px(0.62f), py(0.78f)), -90f, 90f, false, paint)
                canvas.drawArc(RectF(px(0.22f), py(0.14f), px(0.86f), py(0.78f)), -90f, 90f, false, paint)
            }
            APPS -> {
                for (fx in listOf(0.14f, 0.54f)) for (fy in listOf(0.14f, 0.54f)) {
                    canvas.drawRoundRect(RectF(px(fx), py(fy), px(fx + 0.32f), py(fy + 0.32f)), 3f * d, 3f * d, paint)
                }
            }
            THEME -> {
                canvas.drawCircle(px(0.5f), py(0.5f), u * 0.34f, paint)
                val half = Path().apply {
                    moveTo(px(0.5f), py(0.16f))
                    arcTo(RectF(px(0.16f), py(0.16f), px(0.84f), py(0.84f)), -90f, 180f)
                    close()
                }
                canvas.drawPath(half, fillPaint)
            }
            GLOBE -> {
                canvas.drawCircle(px(0.5f), py(0.5f), u * 0.36f, paint)
                canvas.drawLine(px(0.14f), py(0.5f), px(0.86f), py(0.5f), paint)
                val oval = RectF(px(0.32f), py(0.14f), px(0.68f), py(0.86f))
                canvas.drawOval(oval, paint)
            }
            INFO -> {
                canvas.drawCircle(px(0.5f), py(0.5f), u * 0.36f, paint)
                canvas.drawCircle(px(0.5f), py(0.33f), 2.6f * d, fillPaint)
                canvas.drawLine(px(0.5f), py(0.47f), px(0.5f), py(0.68f), paint)
            }
            SHIELD -> {
                val p = Path().apply {
                    moveTo(px(0.5f), py(0.08f))
                    lineTo(px(0.82f), py(0.20f))
                    lineTo(px(0.82f), py(0.48f))
                    cubicTo(px(0.82f), py(0.72f), px(0.66f), py(0.84f), px(0.5f), py(0.92f))
                    cubicTo(px(0.34f), py(0.84f), px(0.18f), py(0.72f), px(0.18f), py(0.48f))
                    lineTo(px(0.18f), py(0.20f))
                    close()
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(px(0.36f), py(0.5f), px(0.47f), py(0.61f), paint)
                canvas.drawLine(px(0.47f), py(0.61f), px(0.65f), py(0.38f), paint)
            }
            BOLT -> {
                val p = Path().apply {
                    moveTo(px(0.55f), py(0.14f))
                    lineTo(px(0.28f), py(0.54f))
                    lineTo(px(0.46f), py(0.54f))
                    lineTo(px(0.42f), py(0.86f))
                    lineTo(px(0.72f), py(0.44f))
                    lineTo(px(0.53f), py(0.44f))
                    close()
                }
                canvas.drawPath(p, paint)
            }
            SIGNAL -> {
                for ((r, sweep) in listOf(0.20f to 90f, 0.33f to 90f)) {
                    val rect = RectF(px(0.5f - r), py(0.62f - r), px(0.5f + r), py(0.62f + r))
                    canvas.drawArc(rect, 180f + (90f - sweep) / 2f + 45f, sweep, false, paint)
                }
                canvas.drawCircle(px(0.5f), py(0.64f), 2.8f * d, fillPaint)
            }
            GAUGE -> {
                val rect = RectF(px(0.12f), py(0.18f), px(0.88f), py(0.94f))
                canvas.drawArc(rect, 150f, 240f, false, paint)
                val a = Math.toRadians(150.0 + 240.0 * 0.72)
                canvas.drawLine(px(0.5f), py(0.56f),
                    px(0.5f) + (u * 0.26f * cos(a)).toFloat(),
                    py(0.56f) + (u * 0.26f * sin(a)).toFloat(), paint)
                canvas.drawCircle(px(0.5f), py(0.56f), 2.6f * d, fillPaint)
            }
            LIST -> {
                for (fy in listOf(0.28f, 0.5f, 0.72f)) {
                    canvas.drawCircle(px(0.2f), py(fy), 2.4f * d, fillPaint)
                    canvas.drawLine(px(0.34f), py(fy), px(0.86f), py(fy), paint)
                }
            }
            CHEVRON -> {
                paint.strokeWidth = 2.2f * d
                val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
                val tipX = if (rtl) 0.36f else 0.64f
                val tailX = if (rtl) 0.64f else 0.36f
                canvas.drawLine(px(tailX), py(0.26f), px(tipX), py(0.5f), paint)
                canvas.drawLine(px(tailX), py(0.74f), px(tipX), py(0.5f), paint)
            }
            ARROW_DOWN -> {
                paint.strokeWidth = 2.3f * d
                canvas.drawLine(px(0.5f), py(0.14f), px(0.5f), py(0.62f), paint)
                canvas.drawLine(px(0.5f), py(0.62f), px(0.30f), py(0.44f), paint)
                canvas.drawLine(px(0.5f), py(0.62f), px(0.70f), py(0.44f), paint)
            }
            ARROW_UP -> {
                paint.strokeWidth = 2.3f * d
                canvas.drawLine(px(0.5f), py(0.86f), px(0.5f), py(0.38f), paint)
                canvas.drawLine(px(0.5f), py(0.38f), px(0.30f), py(0.56f), paint)
                canvas.drawLine(px(0.5f), py(0.38f), px(0.70f), py(0.56f), paint)
            }
            CLOUD -> {
                // Cloud outline (v0.9.8, the "Get free WARP" card):
                // flat bottom, two bumps on top, stroked as one path.
                val p = Path().apply {
                    moveTo(px(0.26f), py(0.74f))
                    lineTo(px(0.74f), py(0.74f))
                    cubicTo(px(0.88f), py(0.74f), px(0.90f), py(0.58f), px(0.80f), py(0.52f))
                    cubicTo(px(0.78f), py(0.36f), px(0.63f), py(0.27f), px(0.53f), py(0.35f))
                    cubicTo(px(0.45f), py(0.23f), px(0.29f), py(0.29f), px(0.28f), py(0.45f))
                    cubicTo(px(0.16f), py(0.49f), px(0.15f), py(0.74f), px(0.26f), py(0.74f))
                    close()
                }
                canvas.drawPath(p, paint)
            }
            MASK -> {
                // Eye-mask (v1.3.4, the MASQUE bottom-nav tab):
                // a rounded band outline with two eye dots — the
                // same stroke weight as every other glyph here.
                canvas.drawRoundRect(
                    RectF(px(0.08f), py(0.30f), px(0.92f), py(0.70f)),
                    u * 0.20f, u * 0.20f, paint
                )
                canvas.drawCircle(px(0.34f), py(0.50f), 2.6f * d, fillPaint)
                canvas.drawCircle(px(0.66f), py(0.50f), 2.6f * d, fillPaint)
            }
            SYNC -> {
                // Two circular arrows (v1.5.0, backup & restore):
                // an arc with an arrowhead at each end, chasing.
                val rect = RectF(px(0.18f), py(0.18f), px(0.82f), py(0.82f))
                canvas.drawArc(rect, -30f, 150f, false, paint)
                canvas.drawArc(rect, 150f, 150f, false, paint)
                // Arrowheads at the arc ends (top-right, bottom-left).
                val a1 = Math.toRadians(-30.0)
                val tipX1 = 0.5f + 0.32f * cos(a1).toFloat()
                val tipY1 = 0.5f + 0.32f * sin(a1).toFloat()
                canvas.drawLine(px(tipX1), py(tipY1), px(tipX1 - 0.02f), py(tipY1 - 0.17f), paint)
                canvas.drawLine(px(tipX1), py(tipY1), px(tipX1 + 0.15f), py(tipY1 + 0.05f), paint)
                val a2 = Math.toRadians(150.0)
                val tipX2 = 0.5f + 0.32f * cos(a2).toFloat()
                val tipY2 = 0.5f + 0.32f * sin(a2).toFloat()
                canvas.drawLine(px(tipX2), py(tipY2), px(tipX2 + 0.02f), py(tipY2 + 0.17f), paint)
                canvas.drawLine(px(tipX2), py(tipY2), px(tipX2 - 0.15f), py(tipY2 - 0.05f), paint)
            }
            HOME -> {
                val p = Path().apply {
                    moveTo(px(0.14f), py(0.48f))
                    lineTo(px(0.5f), py(0.16f))
                    lineTo(px(0.86f), py(0.48f))
                }
                canvas.drawPath(p, paint)
                canvas.drawRoundRect(
                    RectF(px(0.26f), py(0.44f), px(0.74f), py(0.86f)),
                    2f * d, 2f * d, paint
                )
                canvas.drawRoundRect(
                    RectF(px(0.43f), py(0.62f), px(0.57f), py(0.86f)),
                    2f * d, 2f * d, paint
                )
            }
            PLANE -> {
                val p = Path().apply {
                    moveTo(px(0.10f), py(0.52f))
                    lineTo(px(0.90f), py(0.14f))
                    lineTo(px(0.62f), py(0.88f))
                    lineTo(px(0.44f), py(0.64f))
                    close()
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(px(0.44f), py(0.64f), px(0.90f), py(0.14f), paint)
            }
            CODE -> {
                canvas.drawLine(px(0.36f), py(0.28f), px(0.16f), py(0.50f), paint)
                canvas.drawLine(px(0.16f), py(0.50f), px(0.36f), py(0.72f), paint)
                canvas.drawLine(px(0.64f), py(0.28f), px(0.84f), py(0.50f), paint)
                canvas.drawLine(px(0.84f), py(0.50f), px(0.64f), py(0.72f), paint)
                canvas.drawLine(px(0.56f), py(0.20f), px(0.44f), py(0.80f), paint)
            }
            PENCIL -> {
                // Diagonal pencil (v0.9.10, the rename-row hint):
                // stroked body from the top-right eraser end down to
                // a pointed tip at the bottom-left.
                val p = Path().apply {
                    moveTo(px(0.24f), py(0.64f))
                    lineTo(px(0.64f), py(0.24f))
                    lineTo(px(0.76f), py(0.36f))
                    lineTo(px(0.36f), py(0.76f))
                    close()
                }
                canvas.drawPath(p, paint)
                canvas.drawLine(px(0.24f), py(0.64f), px(0.17f), py(0.83f), paint)
                canvas.drawLine(px(0.17f), py(0.83f), px(0.36f), py(0.76f), paint)
                canvas.drawLine(px(0.58f), py(0.30f), px(0.70f), py(0.42f), paint)
            }
        }
    }

    companion object {
        const val HAMBURGER = 1
        const val BACK = 2
        const val CLIPBOARD = 3
        const val FILE = 4
        const val PASTE = 5
        const val QR = 6
        const val SUB = 7
        const val APPS = 8
        const val THEME = 9
        const val GLOBE = 10
        const val INFO = 11
        const val SHIELD = 12
        const val BOLT = 13
        const val SIGNAL = 14
        const val GAUGE = 15
        const val LIST = 16
        const val CHEVRON = 17
        const val ARROW_DOWN = 18
        const val ARROW_UP = 19
        const val CLOUD = 20
        const val PENCIL = 21
        const val MASK = 22
        const val SYNC = 23
        const val HOME = 24
        const val PLANE = 25
        const val CODE = 26
    }
}

/** Title with a horizontal gradient (neon → soft) like the reference hero. */
fun gradientTitle(tv: android.widget.TextView, from: Int, to: Int) {
    tv.post {
        val width = tv.width.takeIf { it > 0 } ?: return@post
        tv.paint.shader = LinearGradient(
            0f, 0f, width.toFloat(), 0f, from, to, Shader.TileMode.CLAMP
        )
        tv.invalidate()
    }
}
