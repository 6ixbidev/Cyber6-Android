# Cyber6 — Roadmap (user-approved list, 2026-12-06)

The user asked for this list to be kept so they can call items one by one
(«دونه دونه بگم بریم سراغشون»). Do not start an item unprompted; the user
names the number. Update the status line as items ship.

## Tier 1 — core completeness
1. [x] **Subscription auto-update** — SHIPPED v1.5.0 (per-subscription toggle, AlarmManager hourly, see SPEC 42) — scheduled background refresh of
   subscriptions (today: manual refresh only). The one basic feature
   missing since v0.5.
2. [x] **Full backup & restore** — SHIPPED v1.5.0 (one JSON, replace-all restore, see SPEC 42) — export/import all profiles + settings
   in one file.
3. [x] **Real speed test** — SHIPPED v1.5.0 (drawer «اسپید تست», Cloudflare endpoints, current-path measurement, see SPEC 42) — download/upload throughput test through the
   tunnel (today: ping only).
4. [x] **Quick Settings tile + auto-connect** — SHIPPED v2.7.0 (+ home-screen
   widget at user request; drawer auto-connect-on-boot toggle, last used
   profile; see ExternalControl.kt) — connect/disconnect tile in the
   phone's QS panel; auto-connect after boot.

## Tier 2 — power for Iranian users
5. [x] **Hysteria2 + TUIC protocols** — SHIPPED v1.6.0 (V2Ray section,
   sing-box exception, see SPEC 44) — importable from mixed subscriptions,
   ping-testable, Iran-mode/per-app/DNS template inherited.
6. [x] **TLS fragmentation** — SHIPPED v1.7.0 (per-profile Off/Mild/Strong
   in Details for Xray TCP TLS/REALITY profiles, finalmask tlshello,
   connect + ping; see SPEC 45) — fragmented handshake to pass deep
   filtering on some operators.
7. [x] **Custom routing rules** — SHIPPED v1.7.0 (drawer «قوانین روتینگ»,
   ordered direct/proxy/block domain+IP rules above Iran mode; MASQUE
   direct/proxy IP only; see SPEC 45) — user-built direct/block/proxy
   lists on top of the Iran-mode preset.

## Tier 3 — professional
8. [x] **Smart Connect** — SHIPPED v1.9.0 (user un-parked
   2026-12-07; hero SMART toggle on V2Ray, AUTO-SCAN toggle on
   WireGuard/MASQUE, auto-scan removed from drawer; Connect
   ping-tests up to 20 group configs in a 6 s budget and dials
   the fastest, fallback through 3; see SPEC 52).
9. [x] **Config export/share** — SHIPPED v1.7.0 (subscription copy/QR;
   V2Ray copy/QR; WireGuard copy/QR/.conf; MASQUE copy/QR/.json wrapper;
   see SPEC 45) — generate link + QR from a profile.
10. [x] **Kill switch** — SHIPPED v2.7.0 (drawer toggle, default off;
    blocking VPN 5 s after an unexpected drop of an established tunnel,
    Cyber6 itself excluded so reconnect works) — if the tunnel drops,
    all traffic stops until it is back.

## Release gate (not a feature)
- [ ] Release signing key + slimmer multi-ABI build (APK is ~73 MB,
  arm64-only, debug-signed), GPLv3 compliance, Cyber6 trademark/store
  check. This is the final door to public release.

## Done recently (context)
- v1.3.2 Xray silent-death fixed (Seq-NULL) — connection solved on-device.
- v1.3.5 Forge via Xray confirmed on-device.
- v1.4.0 Iran phase confirmed on-device by the user («فیکس بود»).

- v1.5.0 shipped ROADMAP items 1–3 (auto-update, backup/restore, speed test);
  v1.5.1 fixed the speed-test upload hang, slow config ping (timeout unit bug),
  and subscription connect — awaiting on-device checks of v1.5.1.
- v1.6.0 shipped ROADMAP item 5 (Hysteria2 + TUIC in the V2Ray section on
  sing-box) — awaiting on-device checks (mixed subscription, ping, connect,
  Chrome search/fresh domain, Iranian site Iran on/off, VLESS/Forge + WG
  no-regression reconnects).
- v1.7.0 shipped ROADMAP items 6 + 7 + 9 together at the user's call
  («نسخه بعدی رو با قابلیت 6-7-9 بسازی»): per-profile TLS fragmentation,
  ordered custom routing rules, and config/subscription export — awaiting
  on-device checks (export copy/QR/file round-trips, fragment mild/strong
  connect+ping, routing direct/proxy/block + MASQUE IP rules, plus the
  v1.6.0 HY2/TUIC checks above).
- v1.7.2 fixed the routing Add/Edit dialog staying on Direct
  (programmatic RadioButtons had no view IDs); user confirmed
  the selection is OK on-device and reported the routing
  behaviour test done.
- v1.7.3 fixed the export dialog hiding copy/QR/file actions
  behind the warning and removed the Engine row from profile
  Details — awaiting on-device export/fragmentation checks.
- v1.8.0 adaptive endpoint scanner (user-called outside the numbered
  roadmap): WARP/MASQUE manual scans escalate in fresh waves when
  responders are thin, WARP adds fallback ports, successful endpoints
  and range/port history are remembered locally, best responders are
  retested, and connect-time auto-scan uses the same policy inside a
  30-second budget — awaiting on-device checks.
- v1.8.1 auto-scan cadence (user-called outside the numbered
  roadmap): per WARP/MASQUE profile, fresh scan every 24 hours;
  inside that window direct connect first and scan only after
  failure — awaiting on-device checks.
- v1.9.0 shipped ROADMAP item 8 (Smart Connect) at the user's
  call with their hero-toggle design — awaiting on-device checks.
