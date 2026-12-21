package com.cyber6.client

import android.app.Activity
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** v3.2.0 in-app guide, Persian + English, follows app language. */
object Guide {
    private fun t(en: String, fa: String) = if (S.fa) fa else en

    val label get() = t("Guide", "راهنما")
    val sub get() = t(
        "Simple help for every part of Cyber6",
        "راهنمای ساده همه بخش‌های Cyber6"
    )

    fun sections(): List<Pair<String, String>> = listOf(
        t("Getting started", "شروع کار") to t(
            "Pick a config, tap the big button, wait for green Connected. " +
                "Tap again to disconnect. Yellow Checking and orange Scanning " +
                "mean Cyber6 is still working — give it a few seconds.",
            "یک کانفیگ انتخاب کنید، دکمه بزرگ را بزنید و منتظر Connected سبز بمانید. " +
                "برای قطع، دوباره بزنید. Checking زرد و Scanning نارنجی یعنی Cyber6 " +
                "هنوز در حال کار است؛ چند ثانیه صبر کنید."
        ),
        "V2Ray" to t(
            "VLESS, VMess, Trojan, Shadowsocks, Hysteria2 and TUIC configs. " +
                "Import links from the clipboard, a file, or a QR code. " +
                "Test all measures real ping for the whole group.",
            "کانفیگ‌های VLESS، VMess، Trojan، Shadowsocks، Hysteria2 و TUIC. " +
                "لینک‌ها را از کلیپ‌بورد، فایل یا QR وارد کنید. " +
                "Test all پینگ واقعی همه کانفیگ‌های گروه را می‌گیرد."
        ),
        "WireGuard" to t(
            "WireGuard and AmneziaWG profiles (.conf). Get free WARP from " +
                "the import panel, or import your own profile. With AUTO-SCAN " +
                "on, Cyber6 finds a working endpoint by itself.",
            "پروفایل‌های WireGuard و AmneziaWG ‏(.conf). از پنل ایمپورت، WARP رایگان " +
                "بگیرید یا پروفایل خودتان را وارد کنید. با AUTO-SCAN روشن، Cyber6 " +
                "خودش اندپوینت سالم پیدا می‌کند."
        ),
        "MASQUE" to t(
            "Cloudflare MASQUE (WARP over HTTPS/QUIC). Endpoint scan runs " +
                "first, then SNI scan, then Connecting. Keep AUTO-SCAN on " +
                "for the easiest experience.",
            "MASQUE کلودفلر (WARP روی HTTPS/QUIC). اول اسکن Endpoint، بعد اسکن " +
                "SNI و بعد Connecting انجام می‌شود. برای راحت‌ترین تجربه، AUTO-SCAN " +
                "را روشن نگه دارید."
        ),
        t("Smart Connect", "اتصال هوشمند") to t(
            "With Smart on, Connect tests configs in batches of 20 by ping " +
                "and connects the fastest that answers. Switch moves to the " +
                "next config in ping rank. Cyber6 also remembers, only on " +
                "your phone, which configs worked well on your network.",
            "با Smart روشن، دکمه Connect کانفیگ‌ها را دسته‌های ۲۰تایی بر اساس پینگ " +
                "تست می‌کند و سریع‌ترینِ جواب‌دهنده را وصل می‌کند. Switch یعنی رفتن " +
                "به رتبه بعدی پینگ. Cyber6 فقط روی گوشی خودتان یادش می‌ماند کدام " +
                "کانفیگ روی شبکه شما خوب کار کرده است."
        ),
        t("Scanning", "اسکن") to t(
            "Scanning tests many endpoints (and SNIs for MASQUE) to find one " +
                "that answers on your operator. Orange means scanning; red " +
                "Connection failed appears only when the scan found nothing.",
            "اسکن اندپوینت‌های زیادی (و برای MASQUE، SNIها) را تست می‌کند تا یکی " +
                "روی اپراتور شما جواب بدهد. نارنجی یعنی در حال اسکن؛ Connection " +
                "failed قرمز فقط وقتی می‌آید که اسکن چیزی پیدا نکرده باشد."
        ),
        t("Pinning configs", "پین کردن کانفیگ") to t(
            "Tap the pin on a config card to keep it near the top of the " +
                "list, right after the selected config. Tap again to unpin.",
            "روی پین کارت کانفیگ بزنید تا نزدیک بالای لیست بماند، درست بعد از " +
                "کانفیگ انتخاب‌شده. برای برداشتن پین، دوباره بزنید."
        ),
        t("Subscriptions", "سابسکریپشن‌ها") to t(
            "A subscription link brings many configs at once and can update " +
                "itself. Long-press a subscription chip to update, rename, " +
                "export or delete it.",
            "لینک سابسکریپشن تعداد زیادی کانفیگ را یکجا می‌آورد و می‌تواند خودش " +
                "به‌روز شود. چیپ سابسکریپشن را نگه دارید تا آپدیت، تغییر نام، " +
                "اکسپورت یا حذفش کنید."
        ),
        t("Sharing a config", "اشتراک‌گذاری کانفیگ") to t(
            "Open a config's Details and use Share: send a QR code or a " +
                "Cyber6 link. The other person taps the link (or scans the " +
                "QR) and the config is added in one tap. Anyone with the " +
                "link can use the config, so share it only with people you trust.",
            "جزئیات کانفیگ را باز کنید و Share را بزنید: QR یا لینک Cyber6 " +
                "بفرستید. طرف مقابل روی لینک می‌زند (یا QR را اسکن می‌کند) و کانفیگ " +
                "با یک لمس اضافه می‌شود. هرکس لینک را داشته باشد می‌تواند از کانفیگ " +
                "استفاده کند، پس فقط با آدم‌های مطمئن به اشتراک بگذارید."
        ),
        t("Important settings", "تنظیمات مهم") to t(
            "Routing & tunnel: per-app tunnel, Iran mode and the ad blocker. " +
                "General settings: Tunnel/Proxy mode, auto-connect on boot and " +
                "Kill Switch. Backup & restore keeps everything in one file. " +
                "Pause keeps the notification so you can Resume from it.",
            "مسیریابی و تانل: تانل برنامه‌ها، حالت ایران و مسدودکننده تبلیغات. " +
                "تنظیمات عمومی: حالت Tunnel/Proxy، اتصال خودکار هنگام روشن شدن و " +
                "Kill Switch. پشتیبان‌گیری همه‌چیز را در یک فایل نگه می‌دارد. " +
                "Pause نوتیفیکیشن را نگه می‌دارد تا از همان‌جا Resume کنید."
        )
    )

    fun show(activity: Activity) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        for ((title, body) in sections()) {
            box.addView(TextView(activity).apply {
                text = title
                textSize = 15.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Ui.NEON)
                setPadding(0, dp(12), 0, dp(4))
            })
            box.addView(TextView(activity).apply {
                text = body
                textSize = 13.5f
                setTextColor(Ui.TEXT_SECONDARY)
                setLineSpacing(0f, 1.25f)
            })
        }
        val scroll = ScrollView(activity).apply { addView(box) }
        CyberDialog.builder(activity)
            .setTitle(label)
            .setView(scroll)
            .setPositiveButton(S.close, null)
            .show()
    }
}
