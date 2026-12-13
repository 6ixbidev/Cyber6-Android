<p align="center">
  <img src=".github/cyber6-logo.png" width="160" alt="Cyber6 logo">
</p>

<h1 align="center">Cyber6 for Android</h1>

<p align="center">
  One Android client for <b>V2Ray, WireGuard and MASQUE</b> — with endpoint
  scanning, Smart Connect and per-app routing.
</p>

<p align="center">
  <a href="https://github.com/6ixbidev/Cyber6-Android/releases/latest"><img src="https://img.shields.io/github/v/release/6ixbidev/Cyber6-Android?label=release" alt="Latest release"></a>
  <a href="https://github.com/6ixbidev/Cyber6-Android/releases"><img src="https://img.shields.io/github/downloads/6ixbidev/Cyber6-Android/total?label=downloads" alt="Downloads"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-blue" alt="GPL-3.0"></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B-green" alt="Android 7.0+">
  <a href="https://t.me/the6ixbiprojects"><img src="https://img.shields.io/badge/Telegram-6ixbi%20Projects-2CA5E0" alt="Telegram"></a>
</p>

## Screenshots

<p align="center">
  <img src="docs/screenshots/v2ray-home.jpg" width="200" alt="V2Ray home">
  <img src="docs/screenshots/wireguard-home.jpg" width="200" alt="WireGuard home">
  <img src="docs/screenshots/wireguard-import.jpg" width="200" alt="WireGuard import">
  <img src="docs/screenshots/masque-import.jpg" width="200" alt="MASQUE import">
</p>

## Download

Get the APK for your device from the
**[latest release](https://github.com/6ixbidev/Cyber6-Android/releases/latest)**:

- `arm64-v8a` — most modern phones
- `armeabi-v7a` — older 32-bit phones
- `universal` — works on every device

> ⚠️ If Play Protect warns you during install, tap **More details →
> Install anyway**. Cyber6 is open source and VirusTotal-clean; the
> warning is a false positive for new VPN apps outside Google Play.

Windows version: [Cyber6-Windows](https://github.com/6ixbidev/Cyber6-Windows) ·
Telegram: [@the6ixbiprojects](https://t.me/the6ixbiprojects)

## Features

- **V2Ray** — VLESS / VMess / Trojan / Shadowsocks on Xray-core,
  v2rayNG-style (VpnService TUN → tun2socks → Xray SOCKS inbound);
  Hysteria2 / TUIC on sing-box
- **WireGuard / AmneziaWG / WARP** — sing-box fork with AmneziaWG
  support, real-handshake endpoint scanner, one-tap free WARP fetch
- **MASQUE** — Cloudflare WARP transport (usque), H2/H3 profile
  fetch, separate endpoint and SNI scanners
- **Smart Connect** — ping-tests your configs and connects to the
  fastest; auto-recovery ping-tests before switching a stalled config
- **Endpoint & SNI scanning** — real handshakes over provider ranges,
  never fixed IPs; auto-scan on network/operator change
- **Per-app tunnel**, custom routing rules (direct / proxy / block),
  Iran mode, ad blocker
- Subscriptions with auto-update, live ping test with sorting,
  backup/restore, speed test, data-usage charts
- Kill switch, Proxy mode, Share VPN over LAN, QS tile + widgets,
  auto-connect on boot
- Persian/English UI, dark/light/system themes. Android 7.0+

## Building

The app is built with the offline manual pipeline in
`build-manual.sh` (no Gradle): it needs a JDK, Android SDK
build-tools 34, kotlinc, and the native cores (Xray/libXray,
sing-box-lx, usque, hev-socks5-tunnel — see `core/*.md` for versions
and sources; core binaries are not committed). Release signing keys
and the built-in subscription URL are injected at packaging time
from a local, git-ignored `release/` config and are not in this
repository.

## License

GPL-3.0-or-later — see [LICENSE](LICENSE) and
[THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

---

## فارسی

**Cyber6** یک کلاینت اندرویدی برای **V2Ray، WireGuard و MASQUE** است:
اتصال هوشمند (Smart Connect)، اسکن اندپوینت و SNI با هندشیک واقعی،
تانل per-app، حالت ایران، ادبلاکر، سابسکریپشن با آپدیت خودکار و
رابط فارسی/انگلیسی. دانلود از
[آخرین ریلیز](https://github.com/6ixbidev/Cyber6-Android/releases/latest)؛
اگه هشدار Play Protect اومد، روی More details بزن و بعد Install anyway
رو انتخاب کن. کانال تلگرام:
[@the6ixbiprojects](https://t.me/the6ixbiprojects)

Special thanks to Katana 🗡️🇯🇵
