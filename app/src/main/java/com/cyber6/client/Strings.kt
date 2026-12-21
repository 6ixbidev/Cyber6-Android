package com.cyber6.client

/**
 * Cyber6 v0.8 — UI strings in English / Persian.
 *
 * The whole UI is built in code (manual build, no layout XML), so
 * strings live here as properties of this holder instead of
 * resources: each property returns the English or the Persian text
 * depending on [fa] (synced from [AppSettings] by every activity
 * before it builds its UI). Switching language recreates the
 * activity; Persian also flips the layout direction to RTL (see
 * [AppSettings.styleWindow]).
 *
 * Digits stay Latin in Persian (the convention of the FA VPN-app
 * community); protocol names (V2Ray / WireGuard / VLESS …) stay
 * Latin in both languages.
 */
object S {
    @Volatile var fa: Boolean = false

    private fun t(en: String, fa: String): String = if (this.fa) fa else en

    // ---- brand / chrome ----
    val appName get() = "Cyber6"
    val settings get() = t("Settings", "تنظیمات")
    val homeLabel get() = t("Home", "خانه")
    val configsLabel get() = t("Configs", "کانفیگ‌ها")
    val autoSelectLabel get() = t("Auto select", "انتخاب خودکار")
    val autoSelectSub get() =
        t("Best config is chosen automatically on connect",
          "بهترین کانفیگ هنگام اتصال خودکار انتخاب می‌شود")
    val secureTools get() = t("Secure network tools", "ابزارهای امن شبکه")
    val configMaker get() = t("Config Maker", "ساخت کانفیگ")
    val iranRoutingLabel get() =
        t("Routing & tunnel", "مسیریابی و تانل")
    val logsLabel get() = t("Logs", "لاگ‌ها")
    val batteryLabel get() = t("Battery Management", "مدیریت باتری")
    val generalSettings get() = t("General settings", "تنظیمات عمومی")
    val xraySettings get() = t("V2Ray settings", "تنظیمات V2Ray")
    val supportLabel get() = t("Support", "پشتیبانی")
    val smartConnectLabel get() = t("Smart Connect", "اتصال هوشمند")
    val smartConnectSub get() =
        t("Pick the best V2Ray config automatically on connect",
          "بهترین کانفیگ V2Ray هنگام اتصال خودکار انتخاب می‌شود")
    val autoScanLabel get() = t("Auto-scan endpoints", "اسکن خودکار اندپوینت")
    val fragmentLabel get() = t("TLS fragmentation", "فرگمنت TLS")
    val fragmentSub get() =
        t("Set per config from its Details page",
          "برای هر کانفیگ از صفحه جزئیاتش تنظیم می‌شود")
    val subscriptionLabel get() = t("Subscriptions", "سابسکریپشن‌ها")
    val subscriptionSub get() =
        t("Auto-update is set inside each subscription",
          "به‌روزرسانی خودکار داخل هر سابسکریپشن تنظیم می‌شود")
    val generalNote get() =
        t("Changes apply on the next connect.",
          "تغییرات از اتصال بعدی اعمال می‌شوند.")
    val xrayNote get() =
        t("V2Ray configs run on Xray; WireGuard/MASQUE keep their own engines.",
          "کانفیگ‌های V2Ray با Xray اجرا می‌شوند؛ WireGuard و MASQUE موتور خودشان را دارند.")
    val makerNote get() =
        t("Paste one or more config links to add them.",
          "یک یا چند لینک کانفیگ را بچسبان تا اضافه شوند.")
    val noLogs get() = t("No logs yet.", "هنوز لاگی نیست.")
    val copyLabel get() = t("Copy", "کپی")
    val copiedLabel get() = t("Copied", "کپی شد")
    val clearLabel get() = t("Clear", "پاک کردن")
    val versionLabel get() = t("Version", "نسخه")
    val batteryOptLabel get() =
        t("Battery optimisation exemption", "معافیت از بهینه‌سازی باتری")
    val batteryOptSub get() =
        t("Android will not put Cyber6 to sleep in the background",
          "اندروید Cyber6 را در پس‌زمینه به خواب نمی‌برد")
    val batteryNote get() =
        t("If Android kills Cyber6 in the background, allow it here.",
          "اگه اندروید Cyber6 رو در پس‌زمینه می‌بنده، از اینجا اجازه بده.")
    val batteryAllow get() = t("Allow", "اجازه دادن")
    val optimizationLevel get() = t("Saving score", "امتیاز صرفه‌جویی")
    val optimizationSub get() =
        t("Based on the saving options below.",
          "بر اساس گزینه‌های صرفه‌جویی پایین.")
    val powerModeLabel get() = t("Consumption profile", "پروفایل مصرف")
    val balancedLabel get() = t("Normal", "عادی")
    val saverLabel get() = t("Economy", "اقتصادی")
    val maxSaverLabel get() = t("Economy+", "اقتصادی پلاس")
    val batterySavingSettings get() =
        t("Saving options", "گزینه‌های صرفه‌جویی")
    val bgStatsLabel get() =
        t("Calmer background stats", "آمار آرام‌تر در پس‌زمینه")
    val bgStatsSub get() =
        t("Refreshes traffic stats less often with the screen off.",
          "با صفحه خاموش، آمار ترافیک کمتر به‌روز می‌شود.")
    val lightNotifLabel get() =
        t("Slower notification refresh", "رفرش کندتر ناتفیکیشن")
    val lightNotifSub get() =
        t("Refreshes the speed in the VPN notification less often.",
          "سرعت داخل ناتفیکیشن VPN کمتر به‌روز می‌شود.")
    val stillEffectsLabel get() =
        t("Reduce home effects", "کم‌کردن افکت‌های خانه")
    val stillEffectsSub get() =
        t("Keeps the dots on the home screen still.",
          "نقطه‌های صفحه اصلی را ثابت نگه می‌دارد.")
    val wireguardSettings get() =
        t("WireGuard settings", "تنظیمات WireGuard")
    val masqueSettings get() = t("MASQUE settings", "تنظیمات MASQUE")
    val masqueScanSub get() =
        t("Endpoint and SNI scans live in each MASQUE profile",
          "اسکن Endpoint و SNI داخل هر پروفایل MASQUE است")
    val masqueEndpointScanSub get() =
        t("MASQUE endpoint scanner", "اسکنر Endpoint ماسکیو")
    val masqueSniScanSub get() =
        t("MASQUE SNI scanner", "اسکنر SNI ماسکیو")
    val testStopped get() = t("Test stopped", "تست متوقف شد")
    val wgScanSub get() =
        t("WARP endpoint scanner lives in each WireGuard profile",
          "اسکنر Endpoint وارپ داخل هر پروفایل WireGuard است")
    val connectionModeLabel get() = t("Connection mode", "حالت اتصال")
    val tunnelVpnLabel get() = t("Tunnel (VPN)", "تانل (VPN)")
    val proxyModeLabel get() = t("Proxy (SOCKS 10808 · HTTP 8080)", "پروکسی (SOCKS 10808 · HTTP 8080)")
    val proxyModeNote get() = t("Proxy mode: no VPN icon; only apps set to use 127.0.0.1:10808 (SOCKS) or 127.0.0.1:8080 (HTTP). Iran mode, per-app tunnel and kill switch do not apply. MASQUE stays Tunnel.", "حالت پروکسی: آیکون VPN نمی‌آید؛ فقط برنامه‌هایی که روی 127.0.0.1:10808 (SOCKS) یا 127.0.0.1:8080 (HTTP) تنظیم شوند. حالت ایران، تانل برنامه‌ها و Kill Switch اعمال نمی‌شوند. MASQUE فقط تانل است.")
    val shareLanLabel get() =
        t("Share VPN on local network", "اشتراک VPN در شبکه محلی")
    val shareLanSub get() =
        t("SOCKS proxy on port 10808 for devices on your Wi-Fi (V2Ray/WireGuard)",
          "پروکسی SOCKS روی پورت 10808 برای دستگاه‌های وای‌فای شما (V2Ray/WireGuard)")
    val dailyLabel get() = t("Daily", "روزانه")
    val weeklyLabel get() = t("Weekly", "هفتگی")
    val monthlyLabel get() = t("Monthly", "ماهانه")
    val shareDataLabel get() = t("Shared data", "داده اشتراکی")
    val shareNote get() =
        t("Connect the other device to the same Wi-Fi or this phone's hotspot, then set its proxy to the IP and port above. Works with V2Ray and WireGuard.",
          "دستگاه دیگر را به همان وای‌فای یا هات‌اسپات این گوشی وصل کن و پروکسی‌اش را روی IP و پورت بالا بگذار. با V2Ray و WireGuard کار می‌کند.")
    val shareReconnectNote get() =
        t("Reconnect the VPN for this to take effect",
          "برای اعمال، VPN را قطع و وصل کن")
    val blockQuicLabel get() = t("Block QUIC", "بستن QUIC")
    val blockQuicSub get() =
        t("Forces apps from QUIC to TCP", "برنامه‌ها را از QUIC به TCP می‌برد")
    val trafficUsageLabel get() = t("Traffic usage", "مصرف ترافیک")
    fun trafficThisMonth(v: String) =
        t("$v this month", "$v در این ماه")
    val privacySecurityLabel get() =
        t("Privacy and security", "حریم خصوصی و امنیت")
    val gpsLabel get() = t("GPS location", "موقعیت GPS")
    val gpsSub get() =
        t("Mock location; select Cyber6 as mock app in developer options",
          "موقعیت جعلی؛ Cyber6 را در گزینه‌های توسعه‌دهنده به‌عنوان برنامه موقعیت جعلی انتخاب کن")
    val blockAdsLabel get() =
        t("Ad blocker", "مسدودکننده تبلیغات")
    val blockAdsSub get() =
        t("Blocks known ad domains (YouTube, Spotify, SoundCloud…) in V2Ray/WireGuard; main content is untouched. Not available on MASQUE",
          "دامنه‌های شناخته‌شده تبلیغات (یوتیوب، اسپاتیفای، ساندکلود…) را در V2Ray/WireGuard می‌بندد؛ محتوای اصلی دست نمی‌خورد. روی MASQUE اعمال نمی‌شود")
    val preventWebRtcLabel get() =
        t("Prevent WebRTC IP Leak", "جلوگیری از نشت IP در WebRTC")
    val preventWebRtcSub get() =
        t("Blocks STUN/TURN ports WebRTC uses to reveal your IP",
          "پورت‌های STUN/TURN که WebRTC برای لو دادن IP استفاده می‌کند را می‌بندد")
    val preventIpv6Label get() =
        t("Prevent IPv6 Leak", "جلوگیری از نشت IPv6")
    val preventIpv6Sub get() =
        t("Blocks IPv6 inside the tunnel so it cannot bypass it",
          "IPv6 را داخل تانل می‌بندد تا بیرون تانل نرود")
    val changesSaveAuto get() =
        t("Changes save automatically", "تغییرات خودکار ذخیره می‌شوند")
    fun importedCount(n: Int) =
        t("$n config(s) added", "$n کانفیگ اضافه شد")
    val about get() = t("About Cyber6", "درباره Cyber6")
    val cancel get() = t("Cancel", "لغو")
    val ok get() = t("OK", "باشه")
    val add get() = t("Add", "افزودن")
    val save get() = t("Save", "ذخیره")
    val delete get() = t("Delete", "حذف")
    val close get() = t("Close", "بستن")

    // ---- connect hero ----
    val connect get() = t("CONNECT", "اتصال")
    val disconnect get() = t("DISCONNECT", "قطع اتصال")
    val switchWord get() = t("SWITCH", "سوئیچ")
    val no get() = t("No", "نه")
    fun replaceConnectionMsg(name: String) = t(
        "Replace the current connection with “$name”?",
        "اتصال فعلی با «$name» جایگزین شود؟"
    )
    val connectingWord get() = t("CONNECTING", "در حال اتصال")
    val statusConnected get() = t("Connected", "متصل شد")
    val statusDisconnected get() = t("Disconnected", "قطع است")
    val statusConnecting get() = t("Connecting…", "در حال اتصال…")
    val statusDisconnecting get() = t("Disconnecting…", "در حال قطع…")
    val statusFailed get() = t("Connection failed", "اتصال ناموفق بود")
    val statusChecking get() = t("Checking…", "در حال بررسی…")
    val failNoInternet get() = t("No internet — waiting for the network", "اینترنت نیست — منتظر شبکه‌ایم")
    val failConfigDead get() = t("The config is not answering", "کانفیگ جواب نمی‌ده")
    fun retryIn(sec: Int) = t("Retrying in ${sec}s", "تلاش مجدد تا ${sec} ثانیه دیگر")
    val retryNow get() = t("Retry", "تلاش مجدد")
    // v3.0.7 (user rule): exactly "IP Point: N", nothing else.
    fun ipCleanLine(score: Int) = "IP Point: $score"
    val ipCleanChecking get() = "IP Point: …"
    val ipCleanFailed get() = "IP Point: —"
    val scanningWord get() = t("SCANNING", "در حال اسکن")
    val statusScanning get() = t("Scanning…", "در حال اسکن…")
    val secureLine get() = t("Your connection is secure", "اتصال شما امن است")
    val tapHintLine get() = t("Tap the button to connect", "برای اتصال، دکمه را بزنید")
    val selectedLabel get() = t("Selected", "انتخاب‌شده")
    val noProfileSelected get() = t("No profile selected", "پروفایلی انتخاب نشده")
    val selectAProfileFirst get() = t("Select a profile first", "اول یک پروفایل انتخاب کنید")
    val importToBegin get() = t("Import a profile to begin", "برای شروع، یک پروفایل وارد کنید")
    val sessionTime get() = t("Session", "مدت اتصال")
    val download get() = t("Download", "دانلود")
    val upload get() = t("Upload", "آپلود")
    val pingLabel get() = t("PING", "پینگ")
    val countryLabel get() = t("COUNTRY", "کشور")
    val networkLabel get() = t("NETWORK", "شبکه")
    val mobileData get() = t("Mobile", "موبایل")
    val ethernet get() = t("Ethernet", "اترنت")
    val offline get() = t("Offline", "آفلاین")
    val connectionsLabel get() = t("CONNECTIONS", "اتصال‌ها")
    // v1.2.2: core-log view (hero LOG card).
    val coreLogTitle get() = t("Core log", "لاگ هسته")
    val copyLog get() = t("Copy", "کپی")
    val logCopied get() = t("Log copied to clipboard", "لاگ در حافظه کپی شد")
    val noCoreLogYet get() = t(
        "No log lines yet — they appear while a sing-box session runs.",
        "هنوز لاگی ثبت نشده — هنگام اتصال با هسته سینگ‌باکس اینجا نمایش داده می‌شود."
    )
    // v1.2.3: All / Errors-only toggle in the core-log view.
    val logShowAll get() = t("All", "همه")
    val logShowErrors get() = t("Errors only", "فقط خطاها")
    val noCoreErrorsYet get() = t(
        "No warnings or errors in this session's log.",
        "در لاگ این اتصال هشدار یا خطایی ثبت نشده است."
    )
    val secure get() = t("Secure", "امن")
    val encrypted get() = t("Encrypted", "رمزنگاری‌شده")
    val fast get() = t("Fast", "سریع")
    val optimized get() = t("Optimized", "بهینه")
    val stable get() = t("Stable", "پایدار")
    val reliable get() = t("Reliable", "قابل اعتماد")
    val dash get() = "—"

    // ---- pages / lists ----
    val pageV2Ray get() = "V2Ray"
    val pageWireGuard get() = "WireGuard"
    val pageMasque get() = "MASQUE"
    val profilesTitle get() = t("Profiles", "پروفایل‌ها")
    val searchProfiles get() = t("Search configs…", "جستجوی کانفیگ…")
    val sortLabel get() = t("Sort", "مرتب‌سازی")
    val sortDefault get() = t("Default", "پیش‌فرض")
    val sortByPing get() = t("By ping", "بر اساس پینگ")
    val sortByName get() = t("By name", "بر اساس نام")
    val testAll get() = t("Test all", "تست همه")
    val importLabel get() = t("Import", "وارد کردن")
    val details get() = t("Details", "جزئیات")
    val pingBtn get() = t("Ping", "پینگ")
    // v3.0.8: pin/unpin a config card (accessibility labels).
    val pinConfig get() = t("Pin config", "پین کردن کانفیگ")
    val unpinConfig get() = t("Unpin config", "آن‌پین کردن کانفیگ")
    val selectedMark get() = t("✓ Selected", "✓ انتخاب‌شده")
    val notTested get() = t("Not tested", "تست نشده")
    val testing get() = t("Testing…", "در حال تست…")
    val testFailed get() = t("Test failed", "تست ناموفق")
    val allProfiles get() = t("All profiles", "همه پروفایل‌ها")
    val defaultGroup get() = t("Default group", "گروه پیش‌فرض")
    val addSubChip get() = t("+ Sub", "+ اشتراک")
    val manualProfiles get() = t("Manual profiles", "پروفایل‌های دستی")
    val noV2RayYet get() = t("No V2Ray profiles yet", "هنوز پروفایل V2Ray ندارید")
    val noWgYet get() = t("No WireGuard profiles yet", "هنوز پروفایل WireGuard ندارید")
    val noMasqueYet get() = t("No MASQUE profiles yet", "هنوز پروفایل MASQUE ندارید")
    val emptyMasqueSub get() =
        t("Fetch a free MASQUE profile from Cloudflare WARP — pick MASQUE H3 or MASQUE H2 in the import panel.",
          "یک پروفایل MASQUE رایگان از WARP کلودفلر بگیرید — در پنل وارد کردن، MASQUE H3 یا MASQUE H2 را انتخاب کنید.")
    val emptyV2RaySub get() =
        t("Import vless / vmess / trojan / ss links and they will show up here.",
          "لینک‌های vless / vmess / trojan / ss را وارد کنید تا اینجا نمایش داده شوند.")
    val emptyWgSub get() =
        t("Import a .conf file (WireGuard / AmneziaWG / WARP) and it will show up here.",
          "یک فایل .conf ‏(WireGuard / AmneziaWG / WARP) وارد کنید تا اینجا نمایش داده شود.")
    val groupEmptyTitle get() = t("No profiles in this group", "در این گروه پروفایلی نیست")
    val groupEmptySub get() =
        t("This subscription group is empty right now — update it with the refresh button, or pick another group.",
          "این گروه اشتراک فعلاً خالی است — با دکمه به‌روزرسانی آن را تازه کنید یا گروه دیگری را انتخاب کنید.")
    val noMatches get() = t("No matches", "موردی پیدا نشد")
    fun noMatchesFor(q: String) = t("No profiles match “$q”.", "پروفایلی با «$q» پیدا نشد.")
    val importAProfile get() = t("Import a profile", "وارد کردن پروفایل")

    // ---- subscriptions ----
    val noSubsYet get() =
        t("No subscriptions yet — tap + Sub or Import to add one",
          "هنوز اشتراکی ندارید — برای افزودن، + اشتراک یا وارد کردن را بزنید")
    fun subsSummary(n: Int) =
        t("$n subscription${if (n == 1) "" else "s"} · long-press a subscription chip to manage it",
          "$n اشتراک · برای مدیریت، چیپ اشتراک را نگه دارید")
    val manualGroupNote get() =
        t("Manual profiles (not from a subscription)", "پروفایل‌های دستی (نه از اشتراک)")
    fun updatedAgo(rel: String, n: Int) = t("Updated $rel · $n profiles", "به‌روزرسانی $rel · $n پروفایل")
    val relNever get() = t("never", "هرگز")
    val relJustNow get() = t("just now", "همین حالا")
    fun relMin(m: Long) = t("$m min ago", "$m دقیقه پیش")
    fun relHours(h: Long) = t("$h h ago", "$h ساعت پیش")
    fun relDays(d: Long) = t("$d d ago", "$d روز پیش")
    val addSubTitle get() = t("Add subscription", "افزودن اشتراک")
    val subNameHint get() = t("Name (optional — defaults to the host)", "نام (اختیاری — پیش‌فرض: میزبان)")
    val subUrlHint get() = t("Subscription URL (optional — blank = group only)", "لینک اشتراک (اختیاری — خالی = فقط گروه)")
    val updateNow get() = t("Update now", "به‌روزرسانی")
    val rename get() = t("Rename", "تغییر نام")
    val renameSubTitle get() = t("Rename subscription", "تغییر نام اشتراک")
    val renameProfileTitle get() = t("Rename profile", "تغییر نام پروفایل")
    fun renamedTo(name: String) = t("Renamed to $name", "نام تغییر کرد: $name")
    val deleteSubTitle get() = t("Delete subscription", "حذف اشتراک")
    fun deleteSubMsg(name: String, n: Int) =
        t("Delete “$name” and its $n profiles?", "«$name» و $n پروفایل آن حذف شود؟")
    val manageSubs get() = t("Subscriptions", "اشتراک‌ها")
    val noSubsToManage get() = t("No subscriptions yet.", "هنوز اشتراکی ندارید.")

    // ---- drawer ----
    val perAppTunnel get() = t("Per-app tunnel", "تونل برنامه‌ها")
    val themeLabel get() = t("Theme", "تم")
    val themeDark get() = t("Dark", "تیره")
    val themeLight get() = t("Light", "روشن")
    val themeSystem get() = t("System", "سیستم")
    val languageLabel get() = t("Language", "زبان")
    val langEnglish get() = "English"
    val langPersian get() = "فارسی"
    val chooseLanguage get() = t("Choose language", "انتخاب زبان")
    val coreLine get() = "sing-box-lx 1.14.7 · arm64"

    // ---- import sheet ----
    val importTitle get() = t("Add profile", "افزودن پروفایل")
    val fromClipboard get() = t("From clipboard", "از کلیپ‌بورد")
    val fromClipboardSub get() = t("Import a copied link, .conf or MASQUE export", "لینک، ‎.conf‎ یا خروجی MASQUE کپی‌شده را وارد کنید")
    val fromFile get() = t("From file", "از فایل")
    val fromFileSub get() = t(".conf, text or MASQUE .json file", "فایل ‎.conf‎، متنی یا ‎.json‎ مربوط به MASQUE")
    val pasteText get() = t("Paste text", "چسباندن متن")
    val pasteTextSub get() = t("Paste a link, .conf or MASQUE export", "لینک، ‎.conf‎ یا خروجی MASQUE را بچسبانید")
    val qrCode get() = t("QR code", "کد QR")
    val qrCodeSub get() = t("Scan with the camera or choose an image", "با دوربین اسکن کنید یا یک عکس انتخاب کنید")
    val subscriptionOpt get() = t("Subscription", "اشتراک")
    val subscriptionOptSub get() = t("Add from a subscription URL", "افزودن از لینک اشتراک")
    // v0.9.8: WARP auto-fetch (WireGuard import panel only). The
    // sub-line is honest about what a tap does: a fresh anonymous
    // free-WARP account is registered with Cloudflare each time.
    val warpFetch get() = t("Get free WARP", "دریافت WARP رایگان")
    val warpFetchSub get() =
        t("Free Cloudflare WARP · a new anonymous account each tap",
          "WARP رایگان کلودفلر · با هر بار، یک حساب ناشناس تازه")
    val warpFetching get() = t("Contacting Cloudflare…", "در حال تماس با کلودفلر…")
    fun warpFetchFailed(msg: String) =
        t("WARP fetch failed: $msg", "دریافت WARP ناموفق بود: $msg")
    // v1.1: MASQUE fetch cards — the ONLY options in the MASQUE
    // import panel. Each tap registers a fresh anonymous WARP
    // device and enrolls a MASQUE key for that transport.
    val masqueFetchH3 get() = t("MASQUE H3", "MASQUE H3")
    val masqueFetchH3Sub get() =
        t("Free Cloudflare WARP over QUIC (UDP 443) · a new anonymous account each tap",
          "WARP رایگان کلودفلر روی QUIC ‏(UDP 443) · با هر بار، یک حساب ناشناس تازه")
    val masqueFetchH2 get() = t("MASQUE H2", "MASQUE H2")
    val masqueFetchH2Sub get() =
        t("Free Cloudflare WARP over HTTP/2 (TCP 443) · a new anonymous account each tap",
          "WARP رایگان کلودفلر روی HTTP/2 ‏(TCP 443) · با هر بار، یک حساب ناشناس تازه")
    val masqueFetching get() = t("Contacting Cloudflare…", "در حال تماس با کلودفلر…")
    val masquePageNote get() =
        t("Fetched from Cloudflare WARP", "دریافت‌شده از WARP کلودفلر")
    fun masqueFetchFailed(msg: String) =
        t("MASQUE fetch failed: $msg", "دریافت MASQUE ناموفق بود: $msg")
    // v1.1.1: MASQUE loudness — a connect/fetch attempt must never
    // die silently (see MainActivity's watchdog + core/MASQUE.md).
    val masqueServiceSilent get() =
        t("MASQUE service did not respond — the engine process gave no sign of life. Please try again.",
          "سرویس MASQUE پاسخ نداد — فرایند موتور هیچ نشانه‌ای از حیات نفرستاد. لطفاً دوباره تلاش کنید.")
    val masqueConnectTimeout get() =
        t("MASQUE connect timed out — the core produced no result.",
          "زمان اتصال MASQUE تمام شد — هسته هیچ نتیجه‌ای نداد.")
    // v1.1.3: the attempt's stage marker names the exact step
    // the :masque process died at (MasqueBridge STAGE_* values).
    fun masqueDiedAtStage(stage: String) =
        t("MASQUE died at stage: $stage — the engine process stopped there. Please try again.",
          "MASQUE در مرحلهٔ $stage متوقف شد — فرایند موتور همان‌جا از کار افتاد. لطفاً دوباره تلاش کنید.")
    // v1.3.1: the Xray twins of the MASQUE loudness strings —
    // the v1.3.0 field report (hero spinning at CONNECTING
    // forever, no VPN icon, no failure record anywhere) was the
    // MASQUE v1.1 silent death repeating on the Xray path,
    // which had no main-process watchdog. The watchdog's two
    // stages use these; the Details trail card uses the rest.
    val xrayServiceSilent get() =
        t("Xray service did not respond — the engine process gave no sign of life. The attempt trail in the profile's Details shows where it stopped.",
          "سرویس Xray پاسخ نداد — فرایند موتور هیچ نشانه‌ای از حیات نفرستاد. ردیابی تلاش در جزئیات پروفایل نشان می‌دهد کجا متوقف شده است.")
    val xrayConnectTimeout get() =
        t("Xray connect timed out — the core produced no result.",
          "زمان اتصال Xray تمام شد — هسته هیچ نتیجه‌ای نداد.")
    fun xrayDiedAtStage(stage: String) =
        t("Xray died at stage: $stage — the engine process stopped there. Please try again.",
          "Xray در مرحلهٔ $stage متوقف شد — فرایند موتور همان‌جا از کار افتاد. لطفاً دوباره تلاش کنید.")
    val xrayServiceNeverReported get() =
        t("The start was issued, but the Xray service never reported back — the engine process died before its first report.",
          "دستور شروع صادر شد، اما سرویس Xray هرگز گزارشی نفرستاد — فرایند موتور پیش از نخستین گزارش از کار افتاده است.")
    val xrayNoFailureRecorded get() =
        t("No failed attempt recorded yet.",
          "هنوز هیچ تلاش ناموفقی ثبت نشده است.")
    val rowDiagnosis get() = t("Diagnosis", "تشخیص")
    val rowEngineLogcat get() = t("Engine logcat", "لاگ‌کت موتور")
    val rowAttempt get() = t("Attempt", "تلاش")
    val secLastFailure get() = t("Last failure", "آخرین خطا")
    val rowFailureStage get() = t("Died at stage", "مرحلهٔ توقف")
    val rowFailureError get() = t("Error", "خطا")
    val rowFailureTime get() = t("When", "زمان")
    val masqueFetchTimeout get() =
        t("MASQUE registration timed out — no response from the engine service.",
          "زمان ثبت MASQUE تمام شد — از سرویس موتور پاسخی نیامد.")
    val pasteDialogTitle get() = t("Import from text", "وارد کردن از متن")
    val pasteHint get() =
        t("Paste a .conf, MASQUE export, or vless:// / vmess:// / trojan:// / ss:// / hysteria2:// / tuic:// links",
          "یک ‎.conf‎، خروجی MASQUE یا لینک‌های vless:// / vmess:// / trojan:// / ss:// / hysteria2:// / tuic:// را بچسبانید")

    // ---- QR scanner ----
    val qrTitle get() = t("Scan QR code", "اسکن کد QR")
    val qrHint get() = t("Point the camera at a QR code", "دوربین را به سمت کد QR بگیرید")
    val qrSizeNote get() =
        t("A single QR holds ~2–3 KB — very long Amnezia configs may not fit in one code; use file or clipboard import for those.",
          "یک کد QR حدود ۲ تا ۳ کیلوبایت جا می‌گیرد — کانفیگ‌های خیلی طولانی Amnezia ممکن است در یک کد جا نشوند؛ برای آن‌ها از فایل یا کلیپ‌بورد استفاده کنید.")
    val qrCameraPermission get() =
        t("Camera permission is needed to scan QR codes", "برای اسکن کد QR، اجازه دوربین لازم است")
    val qrScanCamera get() = t("Scan with camera", "اسکن با دوربین")
    val qrImportImage get() = t("Import from image", "ایمپورت از عکس")
    val qrImageNotFound get() =
        t("No QR code was found in that image", "در این عکس کد QR پیدا نشد")
    val qrNotRecognised get() =
        t("QR content not recognised — expected a config link, a .conf, a MASQUE export, or a subscription URL",
          "محتوای QR شناخته نشد — لینک کانفیگ، ‎.conf‎، خروجی MASQUE یا لینک اشتراک لازم است")
    val qrUrlOnWgPage get() =
        t("That QR is a subscription URL — subscriptions live on the V2Ray page",
          "این QR لینک اشتراک است — اشتراک‌ها در صفحه V2Ray هستند")
    val qrAddSubTitle get() = t("Add as subscription?", "به‌عنوان اشتراک اضافه شود؟")
    val qrAddSubMsg get() =
        t("This QR contains a URL. Add it as a subscription on the V2Ray page?",
          "این QR یک لینک است. به‌عنوان اشتراک در صفحه V2Ray اضافه شود؟")

    // ---- profile detail ----
    val profileDetails get() = t("Profile details", "جزئیات پروفایل")
    val wgProfile get() = t("WireGuard profile", "پروفایل WireGuard")
    val v2rayProfile get() = t("V2Ray profile", "پروفایل V2Ray")
    val masqueProfile get() = t("MASQUE profile", "پروفایل MASQUE")
    val secMasque get() = t("MASQUE", "MASQUE")
    val rowDeviceId get() = t("Device ID", "شناسه دستگاه")
    val rowAccessToken get() = t("Access token", "توکن دسترسی")
    val rowTransportKind get() = t("Transport", "انتقال")
    val masqueScannerCardDesc get() =
        t("Really test candidate MASQUE endpoints with this profile's own credentials (a full TLS + CONNECT-IP handshake) and tap a working one to write it back into this profile.",
          "اندپوینت‌های کاندید MASQUE را با اعتبارنامه‌های خود این پروفایل واقعاً تست کنید (هندشیک کامل TLS + ‏CONNECT-IP) و روی هرکدام که کار کرد بزنید تا در همین پروفایل ثبت شود.")
    val openMasqueScanner get() = t("Open scanner for this profile", "باز کردن اسکنر این پروفایل")
    val openMasqueEndpointScanner get() =
        t("Scan Endpoints for this profile", "اسکن Endpoint این پروفایل")
    val openMasqueSniScanner get() =
        t("Scan SNI for this profile", "اسکن SNI این پروفایل")
    val profileNotFound get() = t("Profile not found", "پروفایل پیدا نشد")
    val useThisProfile get() = t("Use this profile", "استفاده از این پروفایل")
    val secProfile get() = t("Profile", "پروفایل")
    val secSecurity get() = t("Security", "امنیت")
    val secTransport get() = t("Transport", "انتقال")
    val secConfig get() = t("Config", "کانفیگ")
    val secInterface get() = t("Interface", "رابط")
    val secPeer get() = t("Peer", "همتا")
    val secAmnezia get() = t("AmneziaWG obfuscation", "مبهم‌سازی AmneziaWG")
    val secScanner get() = t("Endpoint & IP Scanner", "اسکنر اندپوینت و IP")
    val scannerCardDesc get() =
        t("Really test candidate endpoints with this profile's own keys (WARP: ports 2408 and 500) and tap a working one to write it back into this config.",
          "اندپوینت‌های کاندید را با کلیدهای خود این پروفایل واقعاً تست کنید (WARP: پورت‌های ۲۴۰۸ و ۵۰۰) و روی هرکدام که کار کرد بزنید تا در همین کانفیگ ثبت شود.")
    val openScanner get() = t("Open scanner for this profile", "باز کردن اسکنر این پروفایل")
    val rowName get() = t("Name", "نام")
    val rowProtocol get() = t("Protocol", "پروتکل")
    val rowServer get() = t("Server", "سرور")
    val rowPort get() = t("Port", "پورت")
    val rowSecurity get() = t("Security", "امنیت")
    val rowEncryption get() = t("Encryption", "رمزنگاری")
    val rowFlow get() = t("Flow", "جریان")
    val rowSni get() = "SNI"
    val sniScanStart get() = t("Scan SNI", "اسکن SNI")
    val scanEndpoints get() = t("Scan Endpoints", "اسکن Endpoints")
    val masqueSniHint get() = t(
        "Used from the next connect and scan. Empty or the default restores consumer-masque.cloudflareclient.com. Examples: chatgpt.com, github.com, speedtest.net",
        "از اتصال و اسکن بعدی اعمال می‌شود. خالی یا پیش‌فرض یعنی consumer-masque.cloudflareclient.com. مثال: chatgpt.com، github.com، speedtest.net"
    )
    val rowFingerprint get() = t("Fingerprint", "اثر انگشت")
    val rowTransport get() = t("Transport", "انتقال")
    val rowHost get() = t("Host", "میزبان")
    val rowPath get() = t("Path", "مسیر")
    val rowCipher get() = t("Cipher", "رمز")
    val rowAddress get() = t("Address", "آدرس")
    val rowAssignedV4 get() = t("Assigned IPv4", "IPv4 اختصاص‌یافته")
    val rowAssignedV6 get() = t("Assigned IPv6", "IPv6 اختصاص‌یافته")
    val rowDns get() = "DNS"
    val rowEndpoint get() = t("Endpoint", "اندپوینت")
    val rowAllowedIps get() = t("Allowed IPs", "IPهای مجاز")
    val rowPublicKey get() = t("Public key", "کلید عمومی")
    val rowPrivateKey get() = t("Private key", "کلید خصوصی")
    val rowPresharedKey get() = t("Preshared key", "کلید از پیش اشتراکی")
    val rowKeepalive get() = t("Persistent keepalive", "نگه‌داری اتصال")
    val rowListenPort get() = t("Listen port", "پورت شنود")
    val rowMethod get() = t("Method", "روش")
    val rowPassword get() = t("Password", "گذرواژه")
    val rowPlugin get() = t("Plugin", "پلاگین")
    val rowServiceName get() = t("Service name", "نام سرویس")
    val rowHeaderType get() = t("Header type", "نوع هدر")
    val rowMode get() = t("Mode", "حالت")
    val rowRealityPbk get() = t("Reality public key", "کلید عمومی Reality")
    val rowRealitySid get() = t("Reality short ID", "شناسه کوتاه Reality")
    val rowRealitySpx get() = t("Reality spiderX", "Reality spiderX")
    // v1.6.0 HY2/TUIC detail rows.
    val yes get() = t("Yes", "بله")
    val rowDisableSni get() = t("Disable SNI", "غیرفعال‌کردن SNI")
    val rowInsecure get() = t("Allow insecure", "اجازه ناامن")
    val rowObfs get() = t("Obfuscation", "مبهم‌سازی")
    val rowNetwork get() = t("Network", "شبکه")
    val rowUpMbps get() = t("Upload (Mbps)", "آپلود (Mbps)")
    val rowDownMbps get() = t("Download (Mbps)", "دانلود (Mbps)")
    val rowCongestion get() = t("Congestion control", "کنترل ازدحام")
    val rowUdpRelay get() = t("UDP relay mode", "حالت رله UDP")
    val rowUdpOverStream get() = "UDP over stream"
    val rowZeroRtt get() = "Zero-RTT handshake"
    val rowHeartbeat get() = t("Heartbeat", "ضربان")
    val hidden get() = t("(hidden)", "(پنهان)")
    fun hiddenSuffix() = t("… (hidden)", "… (پنهان)")
    fun copied(label: String) = t("Copied $label", "$label کپی شد")
    val selectedToast get() =
        t("Selected — back on the home page it is the active profile",
          "انتخاب شد — در صفحه اصلی، پروفایل فعال است")

    // ---- per-app ----
    val perAppTitle get() = t("Per-app tunnel", "تونل برنامه‌ها")
    val modeLabel get() = t("Mode", "حالت")
    val modeAll get() = t("All apps use the tunnel", "همه برنامه‌ها از تونل استفاده کنند")
    val modeOnly get() = t("Only selected apps use the tunnel", "فقط برنامه‌های انتخاب‌شده از تونل استفاده کنند")
    val modeExcept get() = t("Selected apps bypass the tunnel", "برنامه‌های انتخاب‌شده تونل را دور بزنند")
    val appsLabel get() = t("Apps", "برنامه‌ها")
    fun appsFound(n: Int, launcher: Int, total: Int) =
        t("$n apps shown · $launcher with launcher · $total found",
          "$n برنامه نمایش داده شده · $launcher دارای آیکون · $total پیدا شده")
    val searchApps get() = t("Search apps…", "جستجوی برنامه…")
    val showSystemApps get() = t("Show system apps", "نمایش برنامه‌های سیستمی")
    val perAppFootnote get() =
        t("Cyber6 itself is not listed — the VPN app always stays outside its own tunnel rules.",
          "خود Cyber6 در فهرست نیست — برنامه VPN همیشه بیرون از قوانین تونل خودش می‌ماند.")
    val noteAllApps get() = t("Every app's traffic goes through the tunnel.", "ترافیک همه برنامه‌ها از تونل می‌گذرد.")
    val noteOnlyEmpty get() =
        t("Only selected apps will use the tunnel — none selected yet, so for now all apps will.",
          "فقط برنامه‌های انتخاب‌شده از تونل استفاده می‌کنند — هنوز هیچ‌کدام انتخاب نشده، پس فعلاً همه استفاده می‌کنند.")
    fun noteOnlyN(n: Int) =
        t("Only the $n selected app(s) will use the tunnel.", "فقط $n برنامه انتخاب‌شده از تونل استفاده می‌کنند.")
    val noteExceptEmpty get() =
        t("Selected apps will bypass the tunnel — none selected yet, so everything uses it.",
          "برنامه‌های انتخاب‌شده تونل را دور می‌زنند — هنوز هیچ‌کدام انتخاب نشده، پس همه از تونل استفاده می‌کنند.")
    fun noteExceptN(n: Int) =
        t("The $n selected app(s) will bypass the tunnel; everything else uses it.",
          "$n برنامه انتخاب‌شده تونل را دور می‌زنند؛ بقیه از تونل استفاده می‌کنند.")
    val noteNextConnect get() = t("Changes apply on the next connect.", "تغییرات در اتصال بعدی اعمال می‌شوند.")
    val noteWhileConnected get() =
        t("You are connected now — changes apply on the next connect (the running tunnel is not restarted).",
          "الان متصل هستید — تغییرات در اتصال بعدی اعمال می‌شوند (تونل در حال اجرا ری‌استارت نمی‌شود).")
    val toastNoAppsSelected get() =
        t("No apps selected yet — until you pick apps below, all apps will use the tunnel",
          "هنوز برنامه‌ای انتخاب نشده — تا وقتی از فهرست پایین انتخاب نکنید، همه برنامه‌ها از تونل استفاده می‌کنند")
    val toastCouldNotListApps get() = t("Could not list installed apps", "فهرست برنامه‌های نصب‌شده خوانده نشد")
    // MIUI/HyperOS hides most installed apps until its own
    // "Get installed apps" permission is granted (device
    // report 2026-12-13: only 31 apps, no Telegram/Instagram).
    val miuiAppsBanner get() = t(
        "Only a few apps are visible. On Xiaomi (MIUI/HyperOS): open Cyber6 settings > Other permissions and enable \"Get installed apps\", then return here — the full list will appear.",
        "فقط چند برنامه دیده می‌شود. در شیائومی (MIUI/HyperOS): تنظیمات Cyber6 ← «مجوزهای دیگر / Other permissions» را باز کنید و مجوز «دریافت لیست برنامه‌ها / Get installed apps» را فعال کنید، بعد به همین صفحه برگردید تا فهرست کامل نمایش داده شود.")
    val openAppSettings get() = t("Open app settings", "باز کردن تنظیمات برنامه")

    // ---- v1.2 features (Iran mode / auto-scan) ----
    val onWord get() = t("On", "روشن")
    val offWord get() = t("Off", "خاموش")
    val iranMode get() = t("Iran mode", "حالت ایران")
    val iranModeSub get() =
        t("Domestic traffic direct, the rest via tunnel — from next connect",
          "ترافیک داخلی مستقیم، بقیه از تونل — از اتصال بعدی")
    val autoConnectBoot get() = t("Auto-connect on boot", "اتصال خودکار هنگام روشن‌شدن")
    val autoConnectBootSub get() =
        t("Connects the last used config after the phone starts",
          "بعد از روشن‌شدن گوشی با آخرین کانفیگ وصل می‌شود")
    val killSwitch get() = t("Kill switch", "کیل سوئیچ")
    val killSwitchSub get() =
        t("If the tunnel drops, all traffic stops until you reconnect",
          "اگه تانل قطع بشه، همه ترافیک تا اتصال دوباره قطع می‌مونه")
    val autoScan get() = t("Auto-scan endpoint", "اتو اسکن اندپوینت")
    val autoScanShort get() = t("AUTO-SCAN", "اتو اسکن")
    val smartConnect get() = t("SMART", "هوشمند")
    val smartTesting get() = t("Finding the fastest config…", "در حال پیدا کردن سریع‌ترین کانفیگ…")
    val smartNoneNote get() =
        t("No config answered — connecting with the selected one",
          "هیچ کانفیگی پاسخ نداد — با کانفیگ انتخاب‌شده وصل می‌شم")
    val smartRetryNote get() =
        t("Connect failed — trying the next fastest config…",
          "اتصال ناموفق بود — تلاش با کانفیگ سریع بعدی…")
    fun smartTestingAll(count: Int) =
        t("Testing all $count configs first — tap to cancel",
          "اول هر $count کانفیگ تست می‌شن — برای لغو لمس کن")
    fun smartTestingBatch(batch: Int, batches: Int) =
        t("Testing batch $batch of $batches — tap to cancel",
          "تست دسته $batch از $batches — برای لغو لمس کن")
    val autoScanSub get() =
        t("Fresh scan every 24 hours; otherwise connects directly and scans only on failure",
          "هر ۲۴ ساعت اسکن تازه؛ در بقیه اتصال‌ها مستقیم و فقط هنگام خطا اسکن می‌شود")
    val scanningEndpoints get() = t("Scanning endpoints…", "در حال اسکن اندپوینت‌ها…")
    // v3.0.8 (user rule): scan-type subtitle under the button,
    // exact wording in both languages.
    val scanningEndpointsLabel get() = "Scanning Endpoints"
    val scanningEndpointLabel get() = "Scanning Endpoint"
    val scanningSniLabel get() = "Scanning SNI"
    val autoScanNoneNote get() =
        t("No endpoint answered — connecting with the current endpoint",
          "اندپوینتی پاسخ نداد — با اندپوینت فعلی وصل می‌شم")
    val autoScanRetryNote get() =
        t("Connect failed — retrying with the next endpoint…",
          "اتصال ناموفق بود — تلاش با اندپوینت بعدی…")
    val autoScanDirectFailedNote get() =
        t("Direct connect failed — scanning for a working endpoint…",
          "اتصال مستقیم ناموفق بود — در حال اسکن برای اندپوینت سالم…")

    // ---- v1.5.0: subscription auto-update ----
    val autoUpdateSub get() = t("Auto-update", "آپدیت خودکار")
    fun autoUpdateSubState(on: Boolean) =
        t("Auto-update: ${if (on) "On" else "Off"}", "آپدیت خودکار: ${if (on) "روشن" else "خاموش"}")
    fun autoUpdateToast(name: String, on: Boolean) =
        if (on) t("Auto-update on for $name — refreshes hourly", "آپدیت خودکار برای $name روشن شد — هر ساعت تازه‌سازی می‌شود")
        else t("Auto-update off for $name", "آپدیت خودکار برای $name خاموش شد")

    // ---- v1.5.0: backup & restore ----
    val backupRestore get() = t("Backup & restore", "پشتیبان‌گیری و بازیابی")
    val backupExport get() = t("Export backup", "خروجی پشتیبان")
    val backupImport get() = t("Import backup", "بازیابی از پشتیبان")
    val backupExportTitle get() = t("cyber6-backup.json", "cyber6-backup.json")
    fun backupConfirmMsg(profiles: Int, subs: Int) =
        t("This REPLACES everything: all current profiles, subscriptions and settings will be overwritten by the backup ($profiles profiles, $subs subscriptions). Continue?",
          "این کار همه‌چیز را جایگزین می‌کند: همهٔ پروفایل‌ها، اشتراک‌ها و تنظیمات فعلی با پشتیبان بازنویسی می‌شوند ($profiles پروفایل، $subs اشتراک). ادامه می‌دهید؟")
    val backupConfirmTitle get() = t("Restore backup?", "بازیابی پشتیبان؟")
    val backupRestoreBtn get() = t("Replace all", "جایگزینی همه")
    fun backupDoneMsg(profiles: Int, subs: Int) =
        t("Backup restored — $profiles profiles, $subs subscriptions", "پشتیبان بازیابی شد — $profiles پروفایل، $subs اشتراک")
    val backupInvalid get() =
        t("That file is not a Cyber6 backup", "این فایل، پشتیبان Cyber6 نیست")
    val backupExported get() = t("Backup saved", "پشتیبان ذخیره شد")

    // ---- v1.7.0: config export/share (ROADMAP item 9) ----
    val exportConfig get() = t("Export config", "اکسپورت کانفیگ")
    val exportSubscription get() = t("Export subscription", "اکسپورت اشتراک")
    val copyLink get() = t("Copy link", "کپی لینک")
    val copyConfig get() = t("Copy config", "کپی کانفیگ")
    val showQr get() = t("Show QR code", "نمایش QR")
    val shareLink get() = t("Share link", "اشتراک‌گذاری لینک")
    val copyShareLink get() = t("Copy Cyber6 link", "کپی لینک Cyber6")
    val importSharedTitle get() = t("Import shared config?", "کانفیگ اشتراکی اضافه شود؟")
    fun importSharedBody(name: String) = t("Add \u201C$name\u201D to Cyber6?", "«$name» به Cyber6 اضافه شود؟")
    val importLabel2 get() = t("Import", "افزودن")
    val saveConfFile get() = t("Save .conf file", "ساخت فایل ‎.conf‎")
    val saveMasqueFile get() = t("Save .json file", "ساخت فایل ‎.json‎")
    val exportWarning get() =
        t("This export contains private connection credentials. Share it only with yourself or someone you trust.",
          "این خروجی شامل اطلاعات محرمانه اتصال است؛ فقط برای خودت یا فرد مورد اعتماد بفرست.")
    val masqueExportWarning get() =
        t("This MASQUE export contains the profile's private key and access token — it duplicates the same registered device. For another person, fetching a fresh MASQUE profile is safer.",
          "خروجی MASQUE شامل کلید خصوصی و توکن دسترسی پروفایل است و همان دستگاه ثبت‌شده را تکثیر می‌کند. برای شخص دیگر، دریافت یک پروفایل MASQUE تازه امن‌تر است.")
    fun exportCopied(what: String) = t("$what copied", "$what انجام شد")
    val exportFileSaved get() = t("Export file saved", "فایل اکسپورت ذخیره شد")
    fun exportFileFailed(msg: String?) =
        t("Could not save export file${if (msg.isNullOrBlank()) "" else ": $msg"}",
          "ذخیره فایل اکسپورت ناموفق بود${if (msg.isNullOrBlank()) "" else ": $msg"}")
    val qrTooLong get() =
        t("This config is too long for one QR code — use copy instead.",
          "این کانفیگ برای یک کد QR خیلی طولانی است؛ از کپی استفاده کن.")
    val qrTooLongFile get() =
        t("This config is too long for one QR code — use copy or save a file instead.",
          "این کانفیگ برای یک کد QR خیلی طولانی است؛ از کپی یا ساخت فایل استفاده کن.")
    val qrExportFailed get() =
        t("Could not create the QR code — use copy instead.",
          "ساخت کد QR ناموفق بود؛ از کپی استفاده کن.")

    // ---- v1.7.0: TLS fragmentation (ROADMAP item 6) ----
    val rowTlsFragment get() = t("TLS fragmentation", "فرگمنت TLS")
    val fragmentOff get() = t("Off", "خاموش")
    val fragmentMild get() = t("Mild", "ملایم")
    val fragmentStrong get() = t("Strong", "قوی")
    val fragmentDialogTitle get() = t("TLS fragmentation", "فرگمنت TLS")
    val fragmentDialogMsg get() =
        t("Splits the TLS handshake (ClientHello) so SNI-based filtering has trouble reading the server name. Only useful when this config is blocked by SNI inspection — it can slow the connection or break some servers, so leave it off while the config already connects. Applies to connect and ping from the next attempt.",
          "هندشیک TLS ‏(ClientHello) را تکه‌تکه می‌کند تا فیلتر مبتنی بر SNI نتواند به‌راحتی نام سرور را بخواند. فقط وقتی کاربرد دارد که این کانفیگ با بازرسی SNI مسدود شود؛ می‌تواند اتصال را کند یا بعضی سرورها را خراب کند، پس تا وقتی کانفیگ وصل می‌شود خاموش بماند. از اتصال و پینگ بعدی اعمال می‌شود.")
    fun fragmentSetToast(value: String) =
        t("TLS fragmentation: $value", "فرگمنت TLS: $value")

    // ---- v1.7.0: custom routing rules (ROADMAP item 7) ----
    val routingRules get() = t("Routing rules", "قوانین روتینگ")
    val routingRulesSub get() =
        t("Your direct / proxy / block rules, above Iran mode — from next connect",
          "قوانین مستقیم / پراکسی / بلاک شما، بالاتر از حالت ایران — از اتصال بعدی")
    val routingIntro get() =
        t("Rules run in list order: the first matching rule wins, then Iran mode, then the tunnel. A domain also matches its subdomains. Changes apply on the next connect.",
          "قوانین به ترتیب فهرست اجرا می‌شوند: اولین قانون منطبق برنده است، بعد حالت ایران و بعد تونل. هر دامنه، زیردامنه‌هایش را هم شامل می‌شود. تغییرات در اتصال بعدی اعمال می‌شوند.")
    val routingMasqueNote get() =
        t("MASQUE limitation: only direct/proxy IP rules apply there — domain and block rules cannot be expressed on that engine.",
          "محدودیت MASQUE: آنجا فقط قوانین IP مستقیم/پراکسی اعمال می‌شوند؛ قوانین دامنه و بلاک روی آن موتور قابل اجرا نیستند.")
    val routingEnabled get() = t("Custom routing", "روتینگ سفارشی")
    val routingAddRule get() = t("Add rule", "افزودن قانون")
    val routingEditRule get() = t("Edit rule", "ویرایش قانون")
    val routingNoRules get() =
        t("No rules yet. Add one to send chosen domains or IPs direct, through the tunnel, or block them.",
          "هنوز قانونی نیست. یکی اضافه کنید تا دامنه‌ها یا IPهای انتخابی مستقیم بروند، از تونل رد شوند یا بلاک شوند.")
    val routingActionDirect get() = t("Direct", "مستقیم")
    val routingActionProxy get() = t("Proxy", "پراکسی")
    val routingActionBlock get() = t("Block", "بلاک")
    // v1.7.1: one-line plain-language hint under the action
    // radios in the rule editor — the bare Direct/Proxy/Block
    // labels were not self-explanatory on first use.
    val routingActionDirectHint get() =
        t("Opens with your own internet — bypasses the VPN.",
          "با اینترنت خودتان باز می‌شود و VPN را دور می‌زند.")
    val routingActionProxyHint get() =
        t("Opens through the VPN tunnel.",
          "از داخل تونل VPN باز می‌شود.")
    val routingActionBlockHint get() =
        t("Does not open at all — the connection is cut (not on MASQUE).",
          "اصلاً باز نمی‌شود؛ اتصال قطع می‌شود (در MASQUE اعمال نمی‌شود).")
    val routingDomainsLabel get() =
        t("Domains (one per line)", "دامنه‌ها (هر خط یکی)")
    val routingDomainsHint get() = t("example.com", "example.com")
    val routingIpsLabel get() =
        t("IPs / CIDRs (one per line)", "IPها / CIDRها (هر خط یکی)")
    val routingIpsHint get() = t("203.0.113.0/24", "203.0.113.0/24")
    val routingRuleEnabled get() = t("Rule enabled", "قانون فعال باشد")
    val routingDelete get() = t("Delete", "حذف")
    val routingEdit get() = t("Edit", "ویرایش")
    val routingMoveUp get() = t("Up", "بالا")
    val routingMoveDown get() = t("Down", "پایین")
    val routingEmptyRule get() =
        t("Add at least one domain or IP.", "دست‌کم یک دامنه یا IP وارد کنید.")
    val routingTooManyEntries get() =
        t("Too many entries in this rule.", "تعداد ورودی‌های این قانون بیش از حد است.")
    fun routingInvalidEntries(entries: String) =
        t("Invalid entries: $entries", "ورودی‌های نامعتبر: $entries")
    fun routingRuleSummary(domains: Int, ips: Int) =
        t("$domains domain(s) · $ips IP range(s)", "$domains دامنه · $ips بازه IP")
    fun routingCount(n: Int) = t("$n rule(s)", "$n قانون")

    // ---- v1.5.0: speed test ----
    val speedTest get() = t("Speed test", "اسپید تست")
    val speedUnit get() = t("Mbps", "Mbps")
    val speedStart get() = t("Start test", "شروع تست")
    val speedAgain get() = t("Test again", "تست دوباره")
    val speedCancel get() = t("Cancel", "لغو")
    val speedPhasePing get() = t("Measuring ping…", "در حال اندازه‌گیری پینگ…")
    val speedPhaseDownload get() = t("Measuring download…", "در حال اندازه‌گیری دانلود…")
    val speedPhaseUpload get() = t("Measuring upload…", "در حال اندازه‌گیری آپلود…")
    val speedDone get() = t("Done", "تمام شد")
    val speedPathTunnel get() =
        t("Measuring through the VPN tunnel (exit path)", "اندازه‌گیری از داخل تونل VPN (مسیر خروجی)")
    val speedPathDirect get() =
        t("Measuring your direct connection (VPN off)", "اندازه‌گیری اتصال مستقیم شما (VPN خاموش)")
    val speedFailed get() =
        t("The test failed — check the connection and retry.", "تست ناموفق بود — اتصال را بررسی و دوباره تلاش کنید.")
    val speedIdle get() =
        t("Press Start to measure ping, download and upload.", "برای اندازه‌گیری پینگ، دانلود و آپلود «شروع تست» را بزنید.")

    // ---- scanner ----
    val scannerTitle get() = t("Endpoint Scanner", "اسکنر اندپوینت")
    val sniScannerTitle get() = t("SNI Scanner", "اسکنر SNI")
    val scanRescan get() = t("Rescan", "اسکن دوباره")
    // v1.1.1: scans start ONLY from this button (no auto-start).
    val scanStart get() = t("Start scan", "شروع اسکن")
    fun scanCandidates(n: Int) = t("Candidates: $n", "کاندیدها: $n")
    val scanStop get() = t("Stop", "توقف")
    val scanModeLabel get() = t("Mode (preselected from profile type)", "حالت (از نوع پروفایل پیش‌انتخاب شده)")
    val scanGenericLabel get() =
        t("Generic mode: candidate IPs / CIDRs, one per line or comma separated (ignored in WARP mode). Bare IPs are tested on port 2408; an IP typed with its own :port keeps that port.",
          "حالت Generic: ‏IP/CIDRهای کاندید، هر خط یکی یا با ویرگول (در حالت WARP نادیده گرفته می‌شود). IPهای ساده روی پورت ۲۴۰۸ تست می‌شوند؛ IPای که با :پورت خودش نوشته شود، همان پورت را نگه می‌دارد.")
    val scanWarpCountLabel get() =
        t("WARP mode: first-wave candidates (max 48, ports 2408 and 500). If fewer than 3 work, fresh waves follow automatically and add fallback ports.",
          "حالت WARP: کاندیدهای موج اول (حداکثر ۴۸، پورت‌های ۲۴۰۸ و ۵۰۰). اگر کمتر از ۳ تا کار کند، موج‌های تازه خودکار ادامه پیدا می‌کنند و پورت‌های جایگزین اضافه می‌شوند.")
    val scanWarpCustomLabel get() =
        t("WARP mode: your extra IPs / CIDRs, one per line or comma separated (optional). They join the built-in ranges in every wave. The field is remembered.",
          "حالت WARP: ‏IP/CIDRهای اضافهٔ شما، هر خط یکی یا با ویرگول (اختیاری). در همهٔ موج‌ها به رنج‌های داخلی می‌پیوندند. این فیلد ذخیره می‌شود.")
    val scanHonestNote get() =
        t("Real adaptive test: every candidate is tried with THIS profile's own keys and listed only if the WireGuard handshake completes and traffic flows. WARP scans continue in fresh waves when results are thin (up to about 90 seconds); successful endpoints are remembered locally to prioritise the next scan.",
          "تست واقعی و تطبیقی: هر کاندید با کلیدهای خود همین پروفایل امتحان می‌شود و فقط وقتی در فهرست می‌آید که هندشیک WireGuard کامل شود و ترافیک عبور کند. اگر نتیجه کم باشد، اسکن WARP با موج‌های تازه ادامه پیدا می‌کند (حداکثر حدود ۹۰ ثانیه)؛ اندپوینت‌های موفق روی گوشی ذخیره می‌شوند تا اسکن بعدی از آن‌ها شروع کند.")
    val scanIdle get() = t("Idle.", "بیکار.")
    fun scanProgress(tested: Int, total: Int, found: Int) =
        t("Tested $tested / $total · found $found", "تست‌شده $tested از $total · یافت‌شده $found")
    fun scanWave(wave: Int, tested: Int, planned: Int, found: Int) =
        t("Wave $wave of 3 · tested $tested / $planned · found $found",
          "موج $wave از ۳ · تست‌شده $tested از $planned · یافت‌شده $found")
    val scanRetesting get() =
        t("Retesting the best endpoints to confirm the ranking…",
          "در حال تست دوبارهٔ بهترین اندپوینت‌ها برای تأیید رتبه‌بندی…")
    val scanTimeLimit get() =
        t("Adaptive scan time limit reached; showing the responders found so far.",
          "سقف زمانی اسکن تطبیقی رسید؛ پاسخ‌دهنده‌های پیداشده نمایش داده می‌شوند.")
    fun scanDone(tested: Int, found: Int) =
        t("Done — tested $tested endpoints, $found working. Tap one to apply it.",
          "تمام شد — $tested اندپوینت تست شد، $found تا کار می‌کند. برای اعمال، روی یکی بزنید.")
    fun scanNoneFound(tested: Int) =
        t("Done — tested $tested endpoints across the adaptive waves, none responded. This network may block UDP, these ranges, or these ports; check the profile keys, try another network, or use MASQUE H2 over TCP/443.",
          "تمام شد — $tested اندپوینت در موج‌های تطبیقی تست شد و هیچ‌کدام پاسخ ندادند. ممکن است این اینترنت UDP، این رنج‌ها یا این پورت‌ها را بسته باشد؛ کلیدهای پروفایل را بررسی کنید، اینترنت دیگری را امتحان کنید یا MASQUE H2 روی TCP/443 را به کار ببرید.")
    val scanRefuseConnected get() =
        t("The VPN is connected. Disconnect it first — the scanner runs its own test core and cannot run alongside a live connection.",
          "VPN متصل است. اول آن را قطع کنید — اسکنر هستهٔ تست خودش را اجرا می‌کند و نمی‌تواند کنار یک اتصال زنده کار کند.")
    val scanCoreBusy get() =
        t("The core is busy — try again in a moment.", "هسته مشغول است — چند لحظه دیگر دوباره تلاش کنید.")
    val scanNoProfile get() =
        t("No profile bound (opened without a profile) — scanning is unavailable.",
          "پروفایلی متصل نیست (بدون پروفایل باز شده) — اسکن در دسترس نیست.")
    fun scanAppliedMsg(endpoint: String, profileName: String) =
        t("Endpoint $endpoint written into \u201C$profileName\u201D",
          "اندپوینت $endpoint در «$profileName» ثبت شد")
    val scanCurrentTag get() = t("current", "فعلی")
    val scanAppliedTag get() = t("applied", "اعمال‌شده")
    // v1.1: MASQUE scanner copy.
    val masqueScanHonestNote get() =
        t("Real adaptive test: every candidate gets a full MASQUE handshake (TLS + CONNECT-IP) with THIS profile's own credentials and is listed only if Cloudflare answers. Thin results continue in fresh waves (up to about 90 seconds); successful endpoints are remembered locally.",
          "تست واقعی و تطبیقی: هر کاندید یک هندشیک کامل MASQUE ‏(TLS + ‏CONNECT-IP) با اعتبارنامه‌های خود همین پروفایل می‌گیرد و فقط وقتی در فهرست می‌آید که کلودفلر پاسخ دهد. اگر نتیجه کم باشد، موج‌های تازه ادامه پیدا می‌کنند (حداکثر حدود ۹۰ ثانیه)؛ اندپوینت‌های موفق روی گوشی ذخیره می‌شوند.")
    val masqueScanResolving get() = t("Resolving candidates…", "در حال آماده‌سازی کاندیدها…")
    fun masqueScanTesting(n: Int) =
        t("Testing $n MASQUE endpoints…", "در حال تست $n اندپوینت MASQUE…")
    fun masqueScanDone(tested: Int, found: Int) =
        t("Done — tested $tested endpoints, $found working. Tap one to apply it.",
          "تمام شد — $tested اندپوینت تست شد، $found تا کار می‌کند. برای اعمال، روی یکی بزنید.")
    fun masqueScanNoneFound(tested: Int) =
        t("Done — tested $tested endpoints across the adaptive waves, none answered. This network may block the transport, ranges, or ports; try another network or the other MASQUE transport (H2 over TCP/443 if this profile is H3).",
          "تمام شد — $tested اندپوینت در موج‌های تطبیقی تست شد و هیچ‌کدام پاسخ ندادند. ممکن است این اینترنت ترنسپورت، رنج‌ها یا پورت‌ها را بسته باشد؛ اینترنت دیگری یا ترنسپورت دیگر MASQUE را امتحان کنید (اگر این پروفایل H3 است، H2 روی TCP/443).")
    fun masqueScanFailed(msg: String) =
        t("Scan could not start: $msg", "اسکن شروع نشد: $msg")
    // v1.1.2: the MASQUE scanner's custom-ranges field (range mode).
    val masqueCustomRangesLabel get() =
        t("Your own IPs / CIDRs, one per line or comma separated (optional). When filled, they REPLACE the built-in 162.159.198–199 ranges and are tested on the same 7 ports (443, 500, 1701, 4443, 4500, 8095, 8443); an IP typed with its own :port is tested on that port only. The field is remembered.",
          "‏IP/CIDRهای خودتان، هر خط یکی یا با ویرگول (اختیاری). وقتی پر باشد، جای رنج‌های داخلی 162.159.198–199 را می‌گیرند و روی همان ۷ پورت (443، 500، 1701، 4443، 4500، 8095، 8443) تست می‌شوند؛ IPای که با :پورت خودش نوشته شود، فقط روی همان پورت تست می‌شود. این فیلد ذخیره می‌شود.")

    // ---- about ----
     val checkUpdatesLabel get() = t("Check for updates", "بررسی به‌روزرسانی")
    val updateAvailableTitle get() = t("New update available", "به‌روزرسانی جدید")
    fun updateAvailableBody(v: String) = t("Cyber6 v$v is available. Download it now?", "نسخه v$v سایبر۶ منتشر شده. دانلود شود؟")
    val downloadLabel get() = t("Download", "دانلود")
    val laterLabel get() = t("Later", "بعداً")
    val upToDate get() = t("Cyber6 is up to date", "Cyber6 به‌روز است")
    val updateCheckFailed get() = t("Could not check for updates", "بررسی به‌روزرسانی ممکن نشد")
    val aboutBody get() = t(
        "Cyber6 — one Android client for V2Ray, WireGuard and " +
            "MASQUE.\n\n" +
            "Endpoint and SNI scanning, Smart Connect, subscriptions, " +
            "per-app routing, Iran mode, custom routing rules, speed " +
            "test, backup and restore, and live traffic stats — in " +
            "Persian and English, dark and light.\n\n" +
            "Special thanks to Katana 🗡️🇯🇵.",
        "Cyber6 — یک کلاینت اندروید برای V2Ray، WireGuard و MASQUE.\n\n" +
            "اسکن اندپوینت و SNI، اتصال هوشمند، اشتراک‌ها، مسیریابی " +
            "برنامه‌ها، حالت ایران، قوانین مسیریابی سفارشی، تست سرعت، " +
            "پشتیبان‌گیری و بازیابی و آمار زنده ترافیک — به فارسی و " +
            "انگلیسی، تیره و روشن.\n\n" +
            "تشکر ویژه از کاتانا 🗡️🇯🇵."
    )

    // ---- toasts / misc (MainActivity) ----
    val deleteProfileTitle get() = t("Delete profile", "حذف پروفایل")
    fun profileDeleted(name: String) = t("Profile deleted — $name", "پروفایل حذف شد — $name")
    val deleteConfig get() = t("Delete config", "حذف کانفیگ")
    val duplicateConfigError get() =
        t("Duplicate config — it already exists and was not added",
          "کانفیگ داپلیکیت است — از قبل وجود دارد و اضافه نشد")
    fun duplicateConfigsSkipped(n: Int) =
        t("$n duplicate config(s) were not added", "$n کانفیگ داپلیکیت اضافه نشد")
    val cleanupConfigs get() = t("Clean up configs", "پاک‌سازی کانفیگ‌ها")
    val deleteDuplicateConfigs get() =
        t("Delete duplicate configs", "حذف کانفیگ‌های داپلیکیت")
    val deleteBrokenConfigs get() =
        t("Delete broken configs (timeout)", "حذف کانفیگ‌های خراب (تایم‌اوت)")
    val noDuplicateConfigs get() =
        t("No duplicate configs in this section", "در این بخش کانفیگ داپلیکیت نیست")
    val noBrokenConfigs get() =
        t("No timed-out configs in V2Ray", "در V2Ray کانفیگ تایم‌اوت نیست")
    fun deleteDuplicatesMsg(n: Int) =
        t("Delete $n duplicate config(s)? One copy of each will remain.",
          "$n کانفیگ داپلیکیت حذف شود؟ از هر کانفیگ یک نسخه می‌ماند.")
    fun deleteBrokenMsg(n: Int) =
        t("Delete $n timed-out V2Ray config(s)?",
          "$n کانفیگ تایم‌اوت V2Ray حذف شود؟")
    fun duplicateConfigsDeleted(n: Int) =
        t("Deleted $n duplicate config(s)", "$n کانفیگ داپلیکیت حذف شد")
    fun brokenConfigsDeleted(n: Int) =
        t("Deleted $n broken config(s)", "$n کانفیگ خراب حذف شد")
    val clipboardEmpty get() = t("Clipboard is empty", "کلیپ‌بورد خالی است")
    val nothingRecognised get() =
        t("Nothing recognised — paste a .conf or a vless/vmess/trojan/ss link",
          "چیزی شناخته نشد — یک ‎.conf‎ یا لینک vless/vmess/trojan/ss بچسبانید")
    fun profileAdded(name: String, badge: String) =
        t("Profile added — $name ($badge)", "پروفایل اضافه شد — $name ‏($badge)")
    fun profilesAdded(n: Int, badges: String) =
        t("Added $n profiles: $badges", "$n پروفایل اضافه شد: $badges")
    val importedToManualGroupNote get() =
        t("the Cyber6 group is locked, so it went to the manual group",
          "گروه Cyber6 قفل است، برای همین به گروه دستی اضافه شد")
    fun couldNotReadFile(msg: String?) = t("Could not read file: $msg", "خواندن فایل ممکن نشد: $msg")
    val vpnPermissionDenied get() =
        t("VPN permission denied — cannot start the tunnel", "اجازه VPN داده نشد — تونل شروع نمی‌شود")
    val pingRunningWait get() =
        t("Ping test is running — wait for it, or stop it from the Test all button",
          "تست پینگ در حال اجراست — صبر کنید یا از دکمه «تست همه» متوقفش کنید")
    fun cannotConnect(msg: String) = t("Cannot connect: $msg", "اتصال ممکن نیست: $msg")
    fun cannotConnectLine(msg: String) = t("Cannot connect — $msg", "اتصال ممکن نیست — $msg")
}
