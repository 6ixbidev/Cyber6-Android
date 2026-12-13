# Cyber6 for Android

One Android client for **V2Ray, WireGuard and MASQUE** — with endpoint
scanning, Smart Connect and per-app routing.

- **V2Ray** (VLESS / VMess / Trojan / Shadowsocks) on Xray-core,
  v2rayNG-style: VpnService TUN → tun2socks → Xray SOCKS inbound.
  Hysteria2 / TUIC run on sing-box as the narrow exception.
- **WireGuard / AmneziaWG / WARP** on a sing-box fork with AmneziaWG
  support, real-handshake endpoint scanner, one-tap free WARP fetch.
- **MASQUE** (Cloudflare WARP transport, usque) with H2/H3 profile
  fetch and separate endpoint / SNI scanners.
- Smart Connect, live ping test with sorting, Iran mode, ad blocker,
  per-app tunnel, routing rules, subscriptions with auto-update,
  backup/restore, speed test, Persian/English UI, dark/light/system
  themes. Android 7.0+.

Windows version: [Cyber6-Windows](https://github.com/6ixbidev/Cyber6-Windows)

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
