package com.cyber6.client

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Share VPN screen, modelled on Every Proxy: HTTP and SOCKS
 * proxy servers with the phone's LAN IP and ports shown for
 * the other device. The servers themselves are inbounds of
 * the running tunnel (V2Ray/WireGuard), so toggling takes
 * effect on the next connect.
 */
class ShareActivity : Activity() {

    private fun dp(v: Int) = Ui.dp(this, v)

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
            text = S.shareLanLabel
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
        root.addView(ScrollView(this).apply { addView(body) },
            LinearLayout.LayoutParams(-1, 0, 1f))

        val ip = lanAddress() ?: "—"
        body.addView(TextView(this).apply {
            text = "IP: $ip"
            textSize = 20f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            background = Ui.cardBg(this@ShareActivity)
            setPadding(dp(12), dp(18), dp(12), dp(18))
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        proxyCard(body, "HTTP", 8080, ip,
            { FeatureStore.shareHttp(this) },
            { FeatureStore.setShareHttp(this, it) })
        proxyCard(body, "SOCKS5", 10808, ip,
            { FeatureStore.shareLan(this) },
            { FeatureStore.setShareLan(this, it) })

        val statsView = TextView(this).apply {
            textSize = 15f
            gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
            background = Ui.cardBg(this@ShareActivity)
            setPadding(dp(12), dp(14), dp(12), dp(14))
        }
        body.addView(statsView, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(12)
        })
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        var lastTotal = 0L
        val poll = object : Runnable {
            override fun run() {
                val up = ShareStats.upBytes
                val down = ShareStats.downBytes
                val total = up + down
                val rate = total - lastTotal
                lastTotal = total
                fun fmt(b: Long) = when {
                    b >= 1_000_000_000L -> String.format("%.2f GB", b / 1e9)
                    b >= 1_000_000L -> String.format("%.1f MB", b / 1e6)
                    b >= 1_000L -> String.format("%.1f KB", b / 1e3)
                    else -> "$b B"
                }
                statsView.text = "${S.shareDataLabel}: ${fmt(total)}\n" +
                    "↓ ${fmt(down)}  ↑ ${fmt(up)}  ·  ${fmt(rate)}/s"
                statsView.setTextColor(
                    if (rate > 0) Ui.STATE_GREEN else Ui.TEXT)
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(poll)
        body.addView(TextView(this).apply {
            text = S.shareNote
            textSize = 12.5f
            setTextColor(Ui.TEXT_MUTED)
            setPadding(dp(4), dp(2), dp(4), 0)
        })
        setContentView(root)
        AppSettings.styleWindow(this, root)
    }

    private fun proxyCard(
        body: LinearLayout, name: String, port: Int, ip: String,
        get: () -> Boolean, set: (Boolean) -> Unit
    ) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.cardBg(this@ShareActivity)
            setPadding(dp(16), dp(14), dp(16), dp(14))
            isClickable = true
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        texts.addView(TextView(this).apply {
            text = name
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.TEXT)
        })
        texts.addView(TextView(this).apply {
            text = "$ip:$port"
            textSize = 13f
            setTextColor(Ui.TEXT_MUTED)
        })
        card.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val state = TextView(this).apply {
            textSize = 14f
            setTypeface(typeface, Typeface.BOLD)
        }
        fun sync() {
            state.text = if (get()) S.onWord else S.offWord
            state.setTextColor(if (get()) Ui.STATE_GREEN else Ui.TEXT_MUTED)
        }
        sync()
        card.addView(TextView(this).apply {
            text = "Copy"
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Ui.NEON)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isClickable = true
            background = Ui.pressBg()
            setOnClickListener {
                val cm = getSystemService(
                    android.content.ClipboardManager::class.java)
                cm.setPrimaryClip(android.content.ClipData.newPlainText(
                    "Cyber6", "$ip:$port"))
                Toast.makeText(this@ShareActivity, "Copied",
                    Toast.LENGTH_SHORT).show()
            }
        })
        card.addView(state)
        card.setOnClickListener {
            set(!get())
            sync()
            val intent = android.content.Intent(
                this, ShareProxyService::class.java)
            if (FeatureStore.shareHttp(this) || FeatureStore.shareLan(this)) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(12)
        })
    }

    private fun lanAddress(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull {
                it is java.net.Inet4Address && it.isSiteLocalAddress
            }?.hostAddress
    }.getOrNull()
}
