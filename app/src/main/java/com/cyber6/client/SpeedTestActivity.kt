package com.cyber6.client

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Cyber6 v1.5.0 — the speed-test page (drawer item «اسپید تست»,
 * ROADMAP item 3). speedtest.net-style: one big live number,
 * ping / download / upload rows underneath, one button.
 *
 * What is measured is decided when the test starts by
 * [SpeedPlan] from the LIVE core state: an Xray session is
 * measured through its SOCKS port (the tunnel), a sing-box /
 * MASQUE session with a plain fetch that rides the TUN, and
 * with no session the direct connection is measured. The page
 * says which path the numbers describe. The engine runs on a
 * worker thread; cancelling (button or leaving the page)
 * stops it between chunks.
 */
class SpeedTestActivity : Activity() {

    private lateinit var pathLabel: TextView
    private lateinit var bigValue: TextView
    private lateinit var phaseLabel: TextView
    private lateinit var pingValue: TextView
    private lateinit var downValue: TextView
    private lateinit var upValue: TextView
    private lateinit var statusLine: TextView
    private lateinit var startButton: TextView

    @Volatile private var engine: SpeedTestEngine? = null
    @Volatile private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        AppSettings.applyTo(this)
        super.onCreate(savedInstanceState)
        buildUi()
        AppSettings.styleWindow(this, findViewById(android.R.id.content))
        showIdle()
    }

    override fun onDestroy() {
        engine?.cancel()
        super.onDestroy()
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        // Top bar (back + title), the shared secondary-screen chrome.
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Ui.BG_PURE)
            setPadding(dp(6), 0, dp(16), 0)
        }
        val backBtn = GlyphView(this, GlyphView.BACK).apply {
            color = Ui.TEXT
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener { finish() }
        }
        toolbar.addView(backBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        toolbar.addView(TextView(this).apply {
            text = S.speedTest
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            setPadding(dp(6), 0, 0, 0)
        })
        root.addView(toolbar, LinearLayout.LayoutParams(-1, dp(56)))
        root.addView(
            View(this).apply { setBackgroundColor(Ui.CARD_BORDER) },
            LinearLayout.LayoutParams(-1, dp(1))
        )

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        pathLabel = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Ui.TEXT_SECONDARY)
            gravity = Gravity.CENTER
        }
        body.addView(pathLabel, LinearLayout.LayoutParams(-1, -2))

        bigValue = TextView(this).apply {
            text = "—"
            textSize = 54f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            gravity = Gravity.CENTER
            Ui.tabular(this)
        }
        body.addView(
            bigValue,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(26) }
        )
        body.addView(TextView(this).apply {
            text = S.speedUnit
            textSize = 13f
            setTextColor(Ui.TEXT_MUTED)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2))
        phaseLabel = TextView(this).apply {
            textSize = 13.5f
            setTextColor(Ui.NEON)
            gravity = Gravity.CENTER
        }
        body.addView(
            phaseLabel,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        )

        // Result card: the three numbers, speedtest.net-style.
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.cardBg(this@SpeedTestActivity)
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        Ui.applyCardShadow(this, card)
        pingValue = addResultRow(card, S.pingLabel, isPing = true)
        card.addView(divider())
        downValue = addResultRow(card, S.download, isPing = false)
        card.addView(divider())
        upValue = addResultRow(card, S.upload, isPing = false)
        body.addView(
            card,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(26) }
        )

        startButton = TextView(this).apply {
            text = S.speedStart
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            gravity = Gravity.CENTER
            background = Ui.cardBg(this@SpeedTestActivity, selected = true)
            isClickable = true
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener { if (running) cancelTest() else startTest() }
        }
        body.addView(
            startButton,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) }
        )

        statusLine = TextView(this).apply {
            textSize = 12.5f
            setTextColor(Ui.TEXT_MUTED)
            gravity = Gravity.CENTER
        }
        body.addView(
            statusLine,
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        )

        setContentView(root)
    }

    /** Append one "label .... value" row to [card]; returns the value view. */
    private fun addResultRow(card: LinearLayout, label: String, isPing: Boolean): TextView {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        row.addView(TextView(this).apply {
            text = label
            textSize = 14f
            setTextColor(Ui.TEXT_SECONDARY)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(this).apply {
            text = "—"
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            Ui.tabular(this)
        }
        row.addView(value)
        if (!isPing) {
            row.addView(TextView(this).apply {
                text = " " + S.speedUnit
                textSize = 12f
                setTextColor(Ui.TEXT_MUTED)
            })
        }
        card.addView(row)
        return value
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Ui.CARD_BORDER)
    }.also {
        it.layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun currentPlan(): Pair<SpeedTransportKind, SpeedPath> {
        val connected = CoreState.status == CoreState.Status.STARTED
        return SpeedPlan.decide(connected, CoreState.engine, CoreState.socksPort)
    }

    private fun showIdle() {
        val (_, path) = currentPlan()
        pathLabel.text = if (path == SpeedPath.TUNNEL) S.speedPathTunnel else S.speedPathDirect
        bigValue.text = "—"
        phaseLabel.text = ""
        pingValue.text = "—"
        downValue.text = "—"
        upValue.text = "—"
        statusLine.text = S.speedIdle
        statusLine.setTextColor(Ui.TEXT_MUTED)
        startButton.text = S.speedStart
    }

    private fun startTest() {
        val (kind, path) = currentPlan()
        val socksPort = CoreState.socksPort
        pathLabel.text = if (path == SpeedPath.TUNNEL) S.speedPathTunnel else S.speedPathDirect
        pingValue.text = "—"
        downValue.text = "—"
        upValue.text = "—"
        bigValue.text = "—"
        statusLine.text = ""
        statusLine.setTextColor(Ui.TEXT_MUTED)
        running = true
        startButton.text = S.speedCancel
        val eng = SpeedTestEngine(SpeedPlan.streamFor(kind, socksPort))
        engine = eng
        Thread {
            eng.run(object : SpeedTestEngine.Listener {
                override fun onPhase(phase: SpeedTestEngine.Phase) {
                    runOnUiThread {
                        if (isFinishing || eng !== engine) return@runOnUiThread
                        phaseLabel.text = when (phase) {
                            SpeedTestEngine.Phase.PING -> S.speedPhasePing
                            SpeedTestEngine.Phase.DOWNLOAD -> S.speedPhaseDownload
                            SpeedTestEngine.Phase.UPLOAD -> S.speedPhaseUpload
                        }
                        if (phase != SpeedTestEngine.Phase.PING) bigValue.text = "0.0"
                    }
                }

                override fun onLive(phase: SpeedTestEngine.Phase, mbps: Double) {
                    runOnUiThread {
                        if (isFinishing || eng !== engine) return@runOnUiThread
                        val text = SpeedMath.formatMbps(mbps)
                        bigValue.text = text
                        when (phase) {
                            SpeedTestEngine.Phase.DOWNLOAD -> downValue.text = text
                            SpeedTestEngine.Phase.UPLOAD -> upValue.text = text
                            SpeedTestEngine.Phase.PING -> Unit
                        }
                    }
                }

                override fun onResult(result: SpeedTestEngine.Result) {
                    runOnUiThread {
                        if (isFinishing || eng !== engine) return@runOnUiThread
                        running = false
                        pingValue.text = SpeedMath.formatPing(result.pingMs)
                        downValue.text = SpeedMath.formatMbps(result.downloadMbps)
                        upValue.text = SpeedMath.formatMbps(result.uploadMbps)
                        bigValue.text = SpeedMath.formatMbps(result.downloadMbps)
                        phaseLabel.text = S.speedDone
                        statusLine.text = ""
                        startButton.text = S.speedAgain
                    }
                }

                override fun onError(message: String) {
                    runOnUiThread {
                        if (isFinishing || eng !== engine) return@runOnUiThread
                        running = false
                        phaseLabel.text = ""
                        statusLine.text = S.speedFailed
                        statusLine.setTextColor(Ui.STATE_RED)
                        startButton.text = S.speedAgain
                    }
                }
            })
        }.start()
    }

    private fun cancelTest() {
        engine?.cancel()
        engine = null
        running = false
        statusLine.setTextColor(Ui.TEXT_MUTED)
        showIdle()
    }
}
