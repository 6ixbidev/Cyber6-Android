package com.cyber6.client

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Traffic usage charts: daily / weekly / monthly, stacked
 *  per protocol, with the overall total on top. */
class UsageActivity : Activity() {
    private fun dp(v: Int) = Ui.dp(this, v)
    private var mode = 0 // 0 daily, 1 weekly, 2 monthly
    private lateinit var chart: ChartView
    private lateinit var totalView: TextView
    private val tabViews = mutableListOf<TextView>()

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.BG_PURE)
            setPadding(dp(6), 0, dp(16), 0)
        }
        toolbar.addView(GlyphView(this, GlyphView.BACK).apply {
            color = Ui.TEXT
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(TextView(this).apply {
            text = S.trafficUsageLabel
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        })
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(20))
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        totalView = TextView(this).apply {
            textSize = 22f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            background = Ui.cardBg(this@UsageActivity)
            setPadding(dp(12), dp(16), dp(12), dp(16))
        }
        body.addView(totalView, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(14)
        })
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        listOf(S.dailyLabel, S.weeklyLabel, S.monthlyLabel)
            .forEachIndexed { i, label ->
                val tv = TextView(this).apply {
                    text = label
                    textSize = 14f
                    gravity = Gravity.CENTER
                    setTypeface(typeface, Typeface.BOLD)
                    setPadding(dp(6), dp(12), dp(6), dp(12))
                    isClickable = true
                    setOnClickListener { mode = i; refresh() }
                }
                tabViews.add(tv)
                tabs.addView(tv, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (i > 0) marginStart = dp(8)
                })
            }
        body.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(14)
        })
        chart = ChartView(this)
        body.addView(chart, LinearLayout.LayoutParams(-1, dp(300)))
        // Legend
        val legend = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        listOf(
            "V2Ray" to 0xFF38BDF8.toInt(),
            "WireGuard" to 0xFF34D17B.toInt(),
            "MASQUE" to 0xFFA855F7.toInt()
        ).forEach { (name, color) ->
            legend.addView(TextView(this).apply {
                text = "■ $name  "
                textSize = 13f
                setTextColor(color)
            })
        }
        body.addView(legend)
        setContentView(root)
        AppSettings.styleWindow(this, root)
        refresh()
    }

    private fun fmt(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format("%.2f GB", bytes / 1e9)
        bytes >= 1_000_000L -> String.format("%.1f MB", bytes / 1e6)
        bytes >= 1_000L -> String.format("%.1f KB", bytes / 1e3)
        else -> "$bytes B"
    }

    private fun refresh() {
        tabViews.forEachIndexed { i, tv ->
            tv.setTextColor(if (i == mode) Ui.NEON else Ui.TEXT)
            tv.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Ui.CARD)
                setStroke(dp(if (i == mode) 2 else 1),
                    if (i == mode) Ui.NEON else Ui.CARD_BORDER)
            }
        }
        val history = ExternalState.trafficHistory(this)
        val fmtDay = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val buckets = mutableListOf<Pair<String, Map<String, Long>>>()
        val cal = Calendar.getInstance()
        when (mode) {
            0 -> for (i in 6 downTo 0) {
                val c = cal.clone() as Calendar
                c.add(Calendar.DAY_OF_YEAR, -i)
                val key = fmtDay.format(c.time)
                buckets.add(
                    SimpleDateFormat("EEE", Locale.US).format(c.time) to
                        (history[key] ?: emptyMap()))
            }
            1 -> for (w in 3 downTo 0) {
                val merged = mutableMapOf<String, Long>()
                for (d in 0..6) {
                    val c = cal.clone() as Calendar
                    c.add(Calendar.DAY_OF_YEAR, -(w * 7 + d))
                    history[fmtDay.format(c.time)]?.forEach { (k, v) ->
                        merged[k] = (merged[k] ?: 0L) + v
                    }
                }
                buckets.add("W${4 - w}" to merged)
            }
            else -> for (m in 5 downTo 0) {
                val c = cal.clone() as Calendar
                c.add(Calendar.MONTH, -m)
                val prefix = SimpleDateFormat("yyyy-MM", Locale.US)
                    .format(c.time)
                val merged = mutableMapOf<String, Long>()
                history.filterKeys { it.startsWith(prefix) }
                    .values.forEach { day ->
                        day.forEach { (k, v) ->
                            merged[k] = (merged[k] ?: 0L) + v
                        }
                    }
                buckets.add(
                    SimpleDateFormat("MMM", Locale.US).format(c.time) to merged)
            }
        }
        val total = buckets.sumOf { it.second.values.sum() }
        totalView.text = fmt(total)
        chart.data = buckets
        chart.invalidate()
    }

    class ChartView(ctx: Context) : View(ctx) {
        var data: List<Pair<String, Map<String, Long>>> = emptyList()
            set(value) { field = value; selected = -1 }
        private var selected = -1
        private var downAt = 0L

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downAt = System.currentTimeMillis()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (System.currentTimeMillis() - downAt >= 250) {
                        selectAt(event.x)
                    }
                    return true
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val idx = if (data.isEmpty()) -1 else
                        (event.x / (width.toFloat() / data.size)).toInt()
                            .coerceIn(0, data.lastIndex)
                    if (idx == selected && event.y < Ui.dp(context, 130)) {
                        selected = -1
                        invalidate()
                    } else {
                        selectAt(event.x)
                    }
                    performClick()
                    return true
                }
                android.view.MotionEvent.ACTION_CANCEL -> return true
            }
            return super.onTouchEvent(event)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        private fun selectAt(x: Float) {
            if (data.isEmpty()) return
            val idx = (x / (width.toFloat() / data.size)).toInt()
                .coerceIn(0, data.lastIndex)
            if (idx != selected) {
                selected = idx
                invalidate()
            }
        }

        private fun fmtBytes(bytes: Long): String = when {
            bytes >= 1_000_000_000L -> String.format("%.2f GB", bytes / 1e9)
            bytes >= 1_000_000L -> String.format("%.2f MB", bytes / 1e6)
            bytes >= 1_000L -> String.format("%.1f KB", bytes / 1e3)
            else -> "$bytes B"
        }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val colors = mapOf(
            "v2ray" to 0xFF38BDF8.toInt(),
            "wireguard" to 0xFF34D17B.toInt(),
            "masque" to 0xFFA855F7.toInt()
        )

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (data.isEmpty()) return
            val max = data.maxOf { it.second.values.sum() }.coerceAtLeast(1L)
            val slot = width.toFloat() / data.size
            val barW = slot * 0.55f
            val chartH = height - Ui.dp(context, 28)
            data.forEachIndexed { i, (label, values) ->
                var y = chartH.toFloat()
                for ((proto, bytes) in values) {
                    val h = chartH * bytes.toFloat() / max
                    paint.color = colors[proto] ?: Ui.NEON
                    val x = i * slot + (slot - barW) / 2
                    canvas.drawRoundRect(x, y - h, x + barW, y, 8f, 8f, paint)
                    y -= h
                }
                paint.color = Ui.TEXT_MUTED
                paint.textSize = Ui.dp(context, 11).toFloat()
                paint.textAlign = Paint.Align.CENTER
                canvas.drawText(label, i * slot + slot / 2,
                    height - Ui.dp(context, 6).toFloat(), paint)
            }
            if (selected in data.indices) {
                val (label, values) = data[selected]
                val lines = listOf(
                    label to Ui.TEXT,
                    "V2Ray: ${fmtBytes(values["v2ray"] ?: 0L)}" to
                        0xFF38BDF8.toInt(),
                    "WireGuard: ${fmtBytes(values["wireguard"] ?: 0L)}" to
                        0xFF34D17B.toInt(),
                    "MASQUE: ${fmtBytes(values["masque"] ?: 0L)}" to
                        0xFFA855F7.toInt(),
                    "Total: ${fmtBytes(values.values.sum())}" to Ui.TEXT
                )
                paint.textSize = Ui.dp(context, 12).toFloat()
                paint.textAlign = Paint.Align.LEFT
                val boxW = lines.maxOf { paint.measureText(it.first) } +
                    Ui.dp(context, 24)
                val lineH = Ui.dp(context, 18).toFloat()
                val boxH = lineH * lines.size + Ui.dp(context, 16)
                val cx = selected * slot + slot / 2
                val left = (cx - boxW / 2).coerceIn(
                    Ui.dp(context, 4).toFloat(), width - boxW - Ui.dp(context, 4))
                val top = Ui.dp(context, 6).toFloat()
                paint.color = Ui.CARD
                canvas.drawRoundRect(left, top, left + boxW, top + boxH,
                    16f, 16f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = Ui.dp(context, 1).toFloat()
                paint.color = Ui.NEON
                canvas.drawRoundRect(left, top, left + boxW, top + boxH,
                    16f, 16f, paint)
                paint.style = Paint.Style.FILL
                lines.forEachIndexed { i, (text, color) ->
                    paint.color = color
                    paint.typeface = if (i == 0 || i == lines.lastIndex)
                        Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    canvas.drawText(text, left + Ui.dp(context, 12),
                        top + Ui.dp(context, 20) + i * lineH, paint)
                }
                paint.typeface = Typeface.DEFAULT
                paint.color = Ui.TEXT_MUTED
                paint.textAlign = Paint.Align.RIGHT
                canvas.drawText("✕", left + boxW - Ui.dp(context, 10),
                    top + Ui.dp(context, 20), paint)
                paint.textAlign = Paint.Align.LEFT
            }
        }
    }
}
