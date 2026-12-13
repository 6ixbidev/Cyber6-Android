# Cyber6 — Xray second engine (v1.0): research + integration record

Date: 2026-12-04 · Everything below was verified in-session against
the actual artifacts and sources named; errors are quoted verbatim.

---

## 1. Why a second engine

The sing-box-lx core cannot represent every V2Ray profile shape.
The user's real case: a VLESS node whose TCP transport uses
`headerType=http` (TCP header obfuscation) — our converter rejects
it with `TCP header obfuscation ('http') is not supported`, because
sing-box has no equivalent of Xray's TCP `http` header camouflage.
Xray-core speaks it natively. v1.0 therefore integrates Xray-core
as a SECOND engine, chosen automatically per profile (see §5);
everything sing-box already handles keeps running on sing-box.

## 2. The library: XTLS/libXray v26.11.9

- **Artifact**: official release asset `libxray-android.zip`
  (52,573,017 bytes) from
  `https://github.com/XTLS/libXray/releases/tag/v26.11.9`,
  containing `libXray.aar` (53,228,649 bytes) + a sources jar.
  Kept at `core/xray/libxray-android/libXray.aar`; the download is
  kept at `core/xray/libxray-android-v26.11.9.zip`.
- **Versions**: libXray CalVer **v26.11.9** = Go module
  **v1.261109.0**; it pins Xray-core
  **v1.260327.1-0.20261109052709-676eaf66f8f0** (go.mod of the
  v26.11.9 tag, checked out and read in-session).
- **Native size**: the AAR carries 4 ABIs; we ship arm64-v8a only:
  `jni/arm64-v8a/libgojni.so` = **34,318,704 bytes** uncompressed.
  Measured APK delta: Cyber6-v1.0.apk = 64,939,711 bytes vs
  v0.9.11's 53,073,528 → **+11,866,183 bytes (+11.32 MiB)**.
- **API** (from the shipped sources jar + the repo at tag
  v26.11.9): a single JSON entrypoint,
  `libXray.LibXray.invoke(requestJson) -> responseJson`:
  request `{"apiVersion": 3, "method": "...", "payload": {...}}`,
  response `{"success": bool, "data": ..., "error": "..."}`.
  Methods: `runXray`, `stopXray`, `testXray`, `pingBatch`,
  `getXrayState`, `xrayVersion`, `getFreePorts`,
  `convertShareLinksToXrayJson`, `convertXrayJsonToShareLinks`,
  `decodeSubscriptionText`, `countGeoData`, `generateAgeKeyPair`.
  Plus Android-only statics: `registerDialerController`,
  `registerListenerController`, `registerProcessFinder`,
  `setDNS` / `resetDNS`.

## 3. The process rule — why Xray lives in `:xray`

libXray's README carries an explicit warning, repeated in its
AGENTS.md ("Load only one independently built Go runtime per
process"):

> "Use only one Go runtime per process. Go does not support
> loading multiple independently built Go runtimes into one
> process. Every native libXray artifact embeds a Go runtime…
> Separate OS processes may each load one Go runtime, so apply
> this rule independently to each process."

Cyber6 already loads libbox.so (a gomobile Go runtime) in the
main process. Loading libgojni.so there too is exactly the
forbidden configuration. **Decision: the library's own sanctioned
architecture — process isolation.** `XrayVpnService` and
`XrayPingService` run in the `:xray` process (manifest
`android:process=":xray"`); the sing-box service stays in the
main process; `Cyber6App.onCreate` detects the `:xray` process
and never touches libbox there; the main process never touches
libXray classes. Coordination is via `XrayBridge` (a state file
in filesDir + package-scoped broadcasts).

Dex note: both AARs ship the gomobile `go.*` support classes.
Their signatures are **identical** between the two builds
(verified class-by-class with `javap` — `go.Seq`, `go.Universe`,
`go.error` and all nested classes), so the build keeps libbox's
copies and strips `go/*` from the libXray jar (d8 rejects
duplicates). Each process loads only its own core's .so, whose
JNI registration binds the shared classes.

## 4. The TUN pattern (the library's documented one)

Read from Xray-core's own source at the pinned version
(`proxy/tun/tun_android.go`, `proxy/tun/handler.go`,
`infra/conf/xray.go`, `common/platform/platform.go`) and
libXray's README ("SetTunFd has been removed…"):

1. The APP builds the Android tunnel itself:
   `VpnService.Builder` (addresses 172.19.0.1/28 +
   fdfe:dcba:9876::1/126 — the same as our sing-box template —
   full routes, DNS 172.19.0.2, MTU 9000, and the per-app
   include/exclude lists) → `establish()` → fd. Because WE build
   the tunnel, the per-app split works for Xray sessions exactly
   as for sing-box sessions.
2. The fd reaches the core through the config root **`env`**
   object: `"env": {"xray.tun.fd": "<fd>"}` (a string; the config
   builder applies env via `os.Setenv` at load). Xray's Android
   TUN (`NewTun`) reads that key, sets the fd non-blocking and
   **duplicates** it (`F_DUPFD_CLOEXEC`) — "the descriptor stays
   with the application"; the core closes only its duplicate.
   Our service injects `env` at start (the fd exists only there),
   together with the metrics listen address.
3. The config carries a native **`tun` inbound**
   (`settings: {name, mtu, gateway, dns, userLevel}` — field
   shapes from `infra/conf/tun.go`). `autoOutboundsInterface` /
   `autoSystemRoutingTable` are deliberately NOT set: with them,
   the TUN handler would register its own bind-to-interface
   dialer controller and override ours.
4. **Socket protect**: `LibXray.registerDialerController` +
   `registerListenerController` with a `DialerController` whose
   `protectFd(fd)` calls `VpnService.protect(fd)` — libXray's
   controller package hooks Xray's system dialer/listener so
   every outbound socket bypasses the TUN. Before start,
   `LibXray.setDNS(controller, "1.1.1.1:53")` installs the
   library's VPN-aware process resolver; after stop,
   `resetDNS()` restores it and a no-op controller replaces the
   protect one (the library's documented recipe).
5. Start/stop: `runXray` / `stopXray` invokes. `runXray` is
   synchronous — it returns after the instance starts, with the
   core's own error text on failure (surfaced verbatim in the UI;
   never a silent hang).

### Traffic stats (implemented, not faked)

libXray's documented metrics pattern: the config carries
`"stats": {}`, `"policy": {"system": {statsInbound/Outbound
Uplink/Downlink: true}}` and `"metrics": {"listen":
"127.0.0.1:<port>"}`; counters are read over plain HTTP from
`http://127.0.0.1:<port>/debug/vars`. The service picks the port
with `getFreePorts` at start and reports it with the STARTED
state; the main process's TrafficMonitor polls it once a second
and computes rates from deltas exactly like the sing-box path.
Keys read: `outbound>>>proxy>>>traffic>>>uplink/downlink`.
Xray exposes NO log-line feed and no live connection count
through this endpoint: the hero's LOG column shows "—" for Xray
sessions (Snapshot.logAvailable=false) instead of a fake 0.
Exit-IP country works unchanged (an HTTPS lookup from the app
process through the tunnel).

## 5. Engine routing (automatic, derived — never stored)

`EngineRouter.engineFor(badge, raw)` runs at every connect/ping
attempt (nothing is persisted on the profile):

- WireGuard family (WG/AWG/WARP) → always SINGBOX.
- V2Ray family → probe with the sing-box converter itself
  (`ConfigBuilder.buildTestConfig`, pure Kotlin): success →
  SINGBOX; an error flagged `unsupportedFeature` → XRAY; any
  other error → SINGBOX (the profile is simply invalid; its
  error surfaces from the sing-box path exactly as before v1.0).
- The capability flag is set at exactly the converter's
  capability-gap throw sites: TCP header obfuscation (VLESS/
  Trojan transport + VMess TCP), unknown transport, unknown
  security type, VMess networks sing-box lacks (kcp…), VMess
  ciphers sing-box dropped. Plain invalid-profile errors (no
  UUID, missing Reality key, flow without security, SS plugin)
  are NOT flagged.

Connect flow: the selected profile's engine decides which
service is started; the stop action stops whichever engine
CoreState says is live. Android allows one VPN at a time and
the engines are never run simultaneously.

## 6. Ping for Xray profiles (implemented)

libXray's `pingBatch` measures a real HTTP round trip through
each outbound (generate_204 semantics, like the sing-box URL
test). Facts that shaped the integration (from
`xray/ping_batch.go` + AGENTS.md):

- At most **5 configs per call** — the app chunks.
- It reads only each config's `outbounds` (+ the named tag), so
  the ping config is outbounds-only (`XrayConfigBuilder
  .buildPingConfig`).
- It **rejects while a managed runXray instance is active**
  ("pingBatch requires an isolated process without a managed
  Xray instance") and process-global core state means it must
  run in the `:xray` process → `XrayPingService` + the
  file/broadcast protocol in XrayBridge. While ANY tunnel is up,
  the UI reports Xray profiles as Skipped with the reason
  (with a sing-box tunnel up, the probe's sockets would be
  measured through the wrong tunnel).

**v1.5.1 addendum — the timeout is SECONDS, and the mutex
serialises calls.** Two facts from this same source tree
(`nodep/measure.go`, `xray/ping_batch.go`, `xray/xray.go`)
that v1.0's integration got wrong or never recorded:

- `MeasureDelay`'s doc states it outright: "timeout means
  how long the http request will be cancelled if no
  response, **in units of seconds**", and `probeOutbound`
  builds `http.Client.Timeout = time.Second * timeout`.
  The library's own test passes `Timeout: 1`. Cyber6 sent
  **4000** (a millisecond value) from v1.0 to v1.5.0, so a
  dead probe could hold a wave for ~66 minutes — the root
  cause of both the "ping is far too slow" field report
  and, via the connect gate, the "cannot connect from a
  subscription group" report. v1.5.1 sends **2**.
- `PingBatch` and `RunXray` both take `coreServerMu` for
  their whole duration. Consequences: pingBatch calls
  serialise against each other AND against a connect's
  runXray; with the 5-config per-call cap, **5 simultaneous
  probes is the hard ceiling** for Xray ping, and a connect
  issued during a batch waits at most for the current wave
  (bounded by the probe timeout now that the unit is fixed).
  v1.5.1 therefore keeps 5-wide waves, publishes results
  after every wave, and lets Connect cancel a batch (the
  service abandons it at the next wave boundary via a
  cancel-flag file).

## 7. Core behaviours discovered during validation

All proven with the real core (desktop harness: a tiny Go
program calling `libxray.Invoke` from the pinned module —
`~/workspace/xray-tmp/harness`, scratch, not shipped):

- **Config validation**: every generated connect config (12
  samples incl. the Forge shape, Reality, WS, XHTTP+extra, KCP,
  VMess http-header, Trojan, SS, VLESS Encryption) passes
  `testXray` construction, as does the ping config. The full
  configs were validated WITH the tun inbound present (its
  device work happens at Start, not construction).
- **Plain-VLESS prohibition**: Xray-core v26 refuses a VLESS (or
  Trojan) outbound with no TLS and no VLESS-Encryption toward a
  public address: "vless without TLS or other encryption is
  prohibited unless the server address is a private IP or
  domain" (`infra/conf/xray.go validateOutboundTransportSecurity`;
  domains are matched against a built-in private-domain list).
  Such profiles fail on Xray with that exact error at connect
  time (surfaced in the UI) — an upstream policy, not a converter
  bug. (They fail on sing-box too — its converter rejects the
  header/transport that routes them here — so no working profile
  regresses.)
- **Removed transports**: the HTTP (h2) transport and the QUIC
  transport are REMOVED in this Xray ("PrintRemovedFeatureError"
  in `infra/conf/transport_internet.go`). Profiles using them
  stay on sing-box, which handles both; the Xray converter
  errors honestly if one is ever routed to it.
- **Cross-check vs libXray's own converter**:
  `convertShareLinksToXrayJson` on the Forge-shaped link emits
  `rawSettings.header {type: "http", request: {path, headers:
  {Host}}}` — semantically identical to our converter's
  `tcpSettings.header` (the core maps rawSettings → TCPSettings;
  ours additionally spells out version/method/User-Agent, which
  the core defaults). NOTEWORTHY: libXray's converter reads the
  query key case-SENSITIVELY (`headerType`) and silently DROPS
  the header for the lowercase `headertype=` spelling that real
  links also use — one reason the app converts in Kotlin (our
  parser lowercases keys) instead of delegating to it.

## 8. What only the phone can prove

The build VM cannot run Android or real tunnels (UDP blocked;
no device). On-device test (the France "Forge" profile is the
test case — see the v1.0 README section for the exact steps):
the Xray service's tunnel bring-up (fd handoff on a real
VpnService), the http-header handshake against the real server,
metrics polling, and per-app routing under the Xray engine.

## 9. v1.2 addendum (2026-12-04) — Iran mode on the Xray engine

Iran mode («حالت ایران», SPEC item 24) applies to Xray
sessions too — but NOT via `geoip:ir`/`geosite:ir` rules:

- **No geo data ships with the library.** The libXray AAR
  contains no geoip.dat/geosite.dat, and the library reads
  them from an external asset directory (its `countGeoData`
  API takes a `datDir`). The app ships no dat dir, so a
  `geoip:ir` routing rule would fail to load. (Shipping the
  ~20 MB v2fly dat files was rejected — the app must not get
  heavy.)
- **What v1.2 does instead:** Xray field rules accept raw
  CIDRs, so `XrayConfigBuilder.buildConnect(..., iranMode =
  true)` inlines the SAME destination set the sing-box
  rule-sets encode — `IranRoutes.CIDR_BYPASS_ALL` (geoip-ir's
  1,780 v4 + 578 v6 CIDRs + the private ranges) — as one field
  rule → the `direct` (freedom) outbound, and switches
  `domainStrategy` from `AsIs` to `IPIfNonMatch` so a sniffed
  domain destination is resolved and can match the IP rule.
  With the toggle off the generated config is byte-identical
  to v1.0/v1.1.
- **Limits, stated plainly:** IP-based matching only — there
  is no geosite/domain bypass on this engine (an Iranian site
  reached by a domain whose IPs are foreign-hosted follows
  the IPs, not the domain). DNS still resolves through the
  proxy path exactly as before.
- **Validation:** XrayTestMain asserts the rule + strategy in
  both modes (75/75), and the real core's `testXray` (desktop
  harness) constructs the Iran-mode config successfully.

## 10. v1.2.9 addendum (2026-12-05) — the Android-contract audit

Trigger: the v1.2.8 field report — profiles connect on
sing-box but do not connect on the Xray engine at all, and
the failure was invisible (no log feed, no stage record, no
captured error). §8's list ("what only the phone can prove")
turned out to be the whole story: the TUN-fd leg had never
run on a device. The audit below re-read the pinned sources
(libXray v26.11.9 repo + Xray-core
v1.260327.1-0.20261109052709-676eaf66f8f0 in the module
cache) against XrayVpnService as shipped through v1.2.8.

### Conforming (verified, no change)

- **(i) env key/mechanism.** `platform.TunFdKey =
  "xray.tun.fd"` (common/platform/platform.go:27). The
  config root `env` is `EnvConfig map[string]string`
  (infra/conf/xray.go:449-462), applied with `os.Setenv`
  in `Config.Build()` (xray.go:599-601) — during
  `core.LoadConfig`, i.e. before instance Start.
  `NewTun` (proxy/tun/tun_android.go) reads it via
  `platform.NewEnvFlag(TunFdKey).GetValue` →
  `os.LookupEnv`. libXray README §3 prescribes exactly
  this ("write `xray.tun.fd` into the Xray config root
  `env` object before calling `runXray`"). Our injection
  — string form, root-level `env`, before the invoke —
  matches.
- **(ii) fd ownership.** tun_android.go NewTun:
  `unix.SetNonblock(fd, true)`, then
  `unix.FcntlInt(fd, F_DUPFD_CLOEXEC, 0)` with the
  comment "the descriptor stays with the application,
  Close ends the reading of a duplicate". The service
  keeps its ParcelFileDescriptor and closes only its
  own copy — matches. (Side effect noted: SetNonblock
  is applied to OUR fd before the dup; the flag is
  shared by the dup. We never read the fd ourselves,
  so this is inert.)
- **(iii-a) setDNS recipe.** libXray's `SetDNS`
  (dns/dns_android.go) REPLACES the process resolver
  (no accumulation); called before runXray with an
  IP:port server ("1.1.1.1:53") and reset after stop —
  the README recipe, followed. The config's own DNS
  module dials through the dispatcher → system dialer
  → the registered controllers, so DNS/bootstrap dials
  are covered by the same protect path as every other
  outbound socket.
- **(iv) TUN settings vs Builder.** On Android, NewTun
  ignores Config.Name/MTU/Gateway/DNS entirely — it
  wraps the env fd; the handler passes only
  config.MTU to the stack (handler.go StackOptions).
  Our config MTU (9000) equals the Builder MTU (9000);
  the config's gateway/dns values mirror the Builder's
  addresses (172.19.0.1/28, fdfe:dcba:9876::1/126) and
  DNS (172.19.0.2), which are the operative ones.
  `autoOutboundsInterface`/`autoSystemRoutingTable`
  remain unset, so the handler never registers its own
  bind-to-interface dialer controller (handler.go
  registers it only when AutoOutboundsInterface != "").
- **(v-a) runXray semantics.** libXray's RunXray
  (xray/xray.go) is synchronous: LoadConfig → New →
  Start → return; errors propagate to the invoke
  response's `error` field, which our invoke() throws
  with the core's text. `getXrayState` returns
  `{"running": bool}` (invoke_model.go:123-124) —
  our optBoolean("running") is the right key.
- **Log config spellings.** infra/conf LogConfig tags:
  `access`, `error`, `logLevel`, `dnsLog`,
  `maskAddress`. Pre-v1.2.9 the builder emitted
  `"loglevel"` — it landed on LogLevel only through
  Go's case-insensitive key matching. v1.2.9 emits the
  canonical `logLevel` plus the file paths.

### Deviations found and fixed in v1.2.9

- **D1 — protect controllers accumulate (the audit's
  hard finding).** `internet.RegisterDialerController`
  (transport/internet/system_dialer.go:217-232) does
  `Controllers = append(Controllers, ctl)`;
  `RegisterListenerController`
  (transport/internet/system_listener.go:194) appends
  to `effectiveListener.controllers`. There is NO
  replace/unregister. Through v1.2.8 the service
  registered a fresh controller on EVERY start and a
  "noop" on stop in the belief it replaced the old
  one; in a long-lived `:xray` process every start
  permanently appended a closure capturing THAT
  service instance, and every dial runs ALL of them
  (system_dialer.go: the Control hook iterates
  Controllers; a controller returning false yields
  errProtectSocket → "failed to apply external
  controller" → the dial fails). A controller
  captured from a destroyed/revoked VpnService
  instance can return false (our wrapper maps
  exceptions to false), poisoning every subsequent
  session in the process. FIX: registration happens
  ONCE per process; the single shared controller
  delegates protect() to a @Volatile active-service
  reference (set at start, cleared at stop); the
  noop registration is gone.
- **D2 — Go was touched before the TUN existed.**
  The start worker's first steps were
  `invoke("getXrayState")` and `invoke("getFreePorts")`
  — libXray calls BEFORE `buildTunnel()`. MASQUE's
  v1.1.2 order fix (device-proven) established the
  opposite order after the v1.1.1 failure (first
  gomobile bridge call wedging before establish():
  no VPN icon, endless CONNECTING). FIX: config read
  → log rotation → establish() → stale-core stop →
  getFreePorts → env/metrics injection → controllers
  → setDNS → runXray, with a stage marker per step.
- **D3 — failures could die silently.** The worker
  caught only `Exception`: an `UnsatisfiedLinkError`
  (an `Error`) from any libXray call killed the
  thread with no ST_ERROR report. onCreate's runtime
  -load failure was only logged, not carried into the
  attempt. And no connect deadline existed, so a
  wedged native call hung the attempt forever.
  FIXES (all MASQUE-precedented): catch Throwable;
  keep `loadError` in onCreate and throw it at start;
  a 30 s service-side connect deadline that reports
  ST_ERROR with the surviving stage and kills the
  process if the worker never settled.

### Instrumented, not confirmable from here

- Whether the EngineProcess runtime load + go.Seq
  rebind holds on the user's device for the `:xray`
  process (the v1.1 latent defect class). If it
  fails, v1.2.9 reports it as the connect error via
  loadError instead of a hang.
- Whether runXray's Start succeeds on a real
  VpnService fd through the tun handler (NewTun →
  stack bring-up). If it fails, the core's own error
  text is now captured verbatim in the ST_ERROR
  report, the xray-last-failure.json record (with
  the stage), and the core's own file log — the
  diagnostic run in README v1.2.9 collects all three.
- Residual gap, stated plainly: there is still no
  UI-side watchdog for the Xray engine (MASQUE has
  one). If the `:xray` process dies natively
  mid-attempt, the hero can sit at CONNECTING until
  the next state change — but the fsync'd stage
  marker and the Details last-failure card name the
  step it died at, which is the evidence the next
  fix needs.

### v1.2.9 logging (replaces §4's "no log feed" note)

The connect config's `log` block points `access` and
`error` at files under filesDir with `logLevel:
"info"` (XrayConfigBuilder.buildConnect's logDir
parameter; MainActivity passes filesDir). The core's
file writer opens them O_APPEND|O_CREATE at 0600
(common/log/logger.go CreateFileLogWriter) with Go's
stdlib prefix (`2006/01/02 15:04:05.000000 [Info]
…`). XrayVpnService rotates both files at each
start. TrafficMonitor.startXray counts their lines
for the hero LOG card; the log view switches source
by live engine and reads them via XrayLog
(chronological merge, errors-only filter, 1000-line
cap, Copy). §4's "LOG shows — for Xray sessions" is
therefore RETIRED; MASQUE remains the only engine
without a log feed. Real-core proof: testXray on
the log-carrying sample creates both files and the
core writes its startup lines into them (the
as-generated sample, whose logDir is the Android
filesDir path, fails desktop construction ONLY
because that directory does not exist here — the
core opens the files at Build time, which is itself
the proof the block is honoured).

### Auto routing, tempered (v1.2.9)

The v1.2.8 `ed`→XRAY Auto rule is removed: the Xray
engine is not device-proven, and Auto must not route
users onto it. ed-marked profiles run on sing-box in
Auto again. This is temporary, pending an on-device
Xray success; the manual Engine override (Details)
is unchanged, and capability-gap profiles still
route to Xray in Auto (no sing-box fallback exists
for them).

## 11. v1.3.0 (2026-12-06) — the leg rebuilt v2rayNG-style; the family is Xray-only

Supersedes §5's routing description and §10's
tempering. User-approved: every working client for
the user's profiles (v2rayNG, NPV Tunnel's V2Ray
mode, v2Box) runs Xray/v2ray-core behind a
tun2socks → SOCKS leg; the core never sees the
Android TUN fd. And by the user's same-day scope
update, sing-box leaves the V2Ray section entirely:
no fallback, no sing-box engine choice for V2Ray
profiles, V2Ray ping via libXray only. sing-box
stays for WireGuard/AmneziaWG, and stays packaged
for all processes because the shared gomobile
go.Seq classes and `EngineProcess`'s shared-runtime
init live in libbox (MASQUE's own runtime is pure
usque in `:masque`; audited — its sources mention
libbox in comments only).

### The leg

`XrayVpnService` (`:xray` process): VpnService TUN
established first (as in v1.2.9's D2 fix) → Xray
core started on a config whose ONLY inbound is a
loopback SOCKS (dynamic port; the service rewrites
the generated port) → **hev-socks5-tunnel**
started on the TUN fd, forwarding to that SOCKS
port with SOCKS5 UDP associate. Stop order:
tun2socks stop (joined) → core stop → TUN close.
The config's tun inbound and the `xray.tun.fd`
env leg are removed. Stage markers gain
`tun2socks_started`; the 30 s stage-naming
deadline, durable `xray-last-failure.json`, and
the file logs in the LOG card are unchanged from
v1.2.9. Per-app mode rides the TUN builder as
before (the app's own package is always excluded
from an Xray TUN — Xray dials its server directly
and the protect controllers cover its sockets).

hev-socks5-tunnel (heiher, MIT, vendored at
`core/tun2socks/hev`, HEAD 0bdd856) was chosen
because it is a plain C library — no second Go
runtime in the `:xray` process (libXray owns it;
a Go tun2socks would collide) — with a small JNI
surface: `TProxyStartService(configPath, fd)`,
`TProxyStopService()` (quit + join),
`TProxyIsRunning()`, `TProxyGetStats()`. The app
binds them via `HevTunnel` (JNI registration
compiled with `-DPKGNAME=com/cyber6/client
-DCLSNAME=HevTunnel`). Its YAML config is written
per session (TUN name/mtu 9000/ipv4/ipv6,
socks5 port + `udp: 'udp'`, log file under
filesDir). `core/tun2socks/build-android.sh`
builds the arm64 .so with the project's NDK;
build-manual.sh packages
`core/tun2socks/prebuilt/arm64-v8a/libhev-socks5-tunnel.so`
when present and warns loudly when absent — an
APK without it is compile-proof only: the service
reports the load failure honestly at stage
`service_started` (field `tunnelLoadError`).

### DNS (v2rayNG's recipe, source-verified)

The connect config's DNS is Xray's internal
module: tag `dns-module`; servers =
`https://cloudflare-dns.com/dns-query` plus,
only for domain-addressed servers, a bootstrap
object `{address: 8.8.8.8, port: 53, domains:
[full:<server domain>], skipFallback: true,
tag: dns-bootstrap}`; hosts pins
`cloudflare-dns.com → [1.1.1.1, 1.0.0.1]`
(xray-core refuses to resolve its own DoH host
through itself — "tries to resolve itself" — and
v2rayNG pins the same host); `queryStrategy:
UseIP`. Routing, in order: `{inboundTag:
[dns-module] → proxy}` (DoH rides the tunnel;
the nameserver dispatches with SkipDNSResolve
and the dns-module inbound tag preserved),
`{inboundTag: [dns-bootstrap] → direct}` (the
bootstrap's plain queries leave via the protected
default dialer), `{inboundTag: [socks-in],
port: 53 → dns-out}` (tun2socks forwards the
device's port-53 UDP/TCP into SOCKS; the dns
outbound answers it through the module), the
Iran CIDR rule (Iran mode only, unchanged), then
`{network: udp, port: 443 → block}` (blackhole —
Chrome QUIC parity with the sing-box path). The
ping config is unchanged (outbounds only).

One core behaviour worth recording: xray-core
verifies client TLS against its EMBEDDED Mozilla
bundle by default (`useSystemCA` defaults false
in tlsSettings; `loadCA(false)` in
transport/internet/tls) — the OS store is NOT
consulted. The DoH nameserver is the exception:
its uTLS config carries no RootCAs, so it uses
the host pool. The shipped config keeps the core
default (real servers chain to Mozilla roots);
the desktop rig's copy of the generated config
sets `useSystemCA: true` so the rig CA verifies —
a rig-only patch.

### Routing (final shape)

`EngineRouter.engineFor`: MASQUE badge → MASQUE;
WG badges → SINGBOX; unknown badge → SINGBOX;
**every V2Ray badge → XRAY, the override
parameter deliberately not consulted.** A stored
legacy override `"singbox"` parses (stored data
keeps loading) but can never route; the Details
picker offers Auto/Xray only and collapses a
stored sing-box to Auto. A profile the Xray
converter rejects (e.g. `type=http` in its
removed-transport sense — h2) fails connect and
ping with the converter's message: an honest
per-profile dead-end, by the user's order.

### Rig (desktop, real core 26.11.9)

Client = the generated connect config for the
field shape localised to a fake Xray WS+TLS
origin (CLI core built from the pinned sources;
the libXray wrapper shares the bundle behaviour
above). Proven: HTTPS fetch through the SOCKS
inbound byte-exact; the port-53 → dns-out → DoH
chain answered by the fake DoH through the
tunnel (`got answer: example.com. TypeA ->
[127.0.0.3], rtt 9.75 ms` in the core log; the
fake server logged the query); UDP/443 took the
block detour; a plain UDP datagram dispatched
via XUDP to the origin's freedom (the VM blocks
userspace UDP sendto with EPERM, so UDP's last
hop is sandbox-limited here, as in the v1.2.x
rigs); testXray 15/16 (logdir sample: Android
path only). **Device-only, still unproven: the
TUN → tun2socks leg itself** — no TUN exists on
the desktop, and this build's APK does not yet
contain the tun2socks .so (see the build gate in
README v1.3.0).

## 12. v1.3.1 addendum (2026-12-06) — the silent death, forensically closed

Field result for the completed v1.3.0: Connect →
CONNECTING forever, no VPN icon, WG fine, and
Details → Last failure EMPTY. The :xray process
died before its first `report()` — every durable
record was written by that process, the first of
them inside `startXray()`, while `onCreate` runs
two native loads first (EngineProcess
loadXrayRuntime: go.Seq init → libbox → libgojni;
then HevTunnel.load). A native crash in a load is
uncatchable; the main process had no Xray
watchdog (MASQUE has had one since v1.1.1), so
nothing settled the hero, ever.

Forensic verdicts on the artifact and contract:

- **hev .so clean.** The copy inside the shipped
  APK is md5-identical to the analysed prebuilt
  (`75c873235f39ac38b0914e865b1a05f9`, 341,592 B).
  NEEDED: libc/libm/libdl only. Symbol versions:
  LIBC and LIBC_N only → ≤ API 24, far below the
  device. `JNI_OnLoad` exported (264 B). The
  registration class string embedded in the binary
  is exactly `com/cyber6/client/HevTunnel` (the
  PKGNAME/CLSNAME defines took effect; no upstream
  `hev/htproxy`/`TProxyService` strings remain),
  and hev-jni.c's table — `TProxyStartService
  (Ljava/lang/String;I)Z`, `TProxyStopService
  ()Z`, `TProxyIsRunning ()Z`, `TProxyGetStats
  ()[J` — matches HevTunnel.kt exactly. JNI_OnLoad
  itself is trivial C (GetEnv, FindClass,
  RegisterNatives, pthread_key_create,
  mutex_init). Not rebuilt in v1.3.1.
- **Manifest unchanged.** XrayVpnService's
  declaration is identical in the v1.2.9 and
  v1.3.0 APKs (aapt2 xmltree: BIND_VPN_SERVICE,
  exported=false, `:xray`, foregroundServiceType
  0x400). The foreground-service start path is
  the same startForegroundService-from-foreground
  pattern MASQUE uses successfully.
- **The gap was evidentiary, not (provably) a
  code defect in the leg.** Death routes before
  the first durable write, in order: Cyber6App
  (benign), service class init (the companion's
  DialerController object — a plain gomobile
  interface implementation; construction calls
  no native code), onCreate's native loads
  (uncatchable if they crash natively),
  onStartCommand's notification build, then
  startXray's first report. v1.3.1 instruments
  exactly this span from the OTHER side: the
  main process now writes the attempt's first
  records itself.

What v1.3.1 adds (SPEC item 35): the
XrayBridge attempt trail (`xray-trail.jsonl`,
append-only JSONL, fsync per entry; main-side
stages `connect_requested`, `config_error`,
`hev_probe_ok`, `hev_probe_failed`,
`service_start_issued`, `service_start_failed`,
`vpn_permission_denied`; service-side stage
markers + `report_*` entries appended centrally
by report()/markStage()); the main-process hev
load probe (load-only; a failure is the connect
error, recorded, no spin); the guarded service
start; the main-process two-stage watchdog
(12 s silent / 40 s died-at-stage, persisted
across recreation, armed at issue time); the
always-visible Details card (failure record +
full trail + the "service never reported"
Diagnosis row); and the consent-denial unwind.
If the leg still dies on-device, the trail the
user copies out of Details will name the exact
step — that is the evidence the next fix gets
built on, instead of another round of symptom
archaeology.

## 13. v1.3.2 addendum (2026-12-06) — the core-start death, convicted at the symbol level

Field result for v1.3.1 (the trail did its job): the
user's screenshot of Details → Last failure showed
`connect_requested → hev_probe_ok →
service_start_issued → service_started ("starting") →
tun_established ("stage")` — then nothing, all
stamps within one second. So in v1.3.1 the service
lived, the TUN was established, and the attempt died
inside the start worker's post-establish window,
before `core_start_called`. The exact statement
sequence in that window (XrayVpnService, v1.3.1):

1. `stopTunnelLayer()` — no-op on a fresh start.
2. `isCoreRunning()` → `LibXray.invoke(getXrayState)`
   — FIRST libXray touch (also runs LibXray's
   <clinit>: Seq.touch + native _init).
3. (stale only) `LibXray.invoke(stopXray)`.
4. `freePorts(2)` → `LibXray.invoke(getFreePorts)`.
5. JSONObject parse / SOCKS-port rewrite (pure JVM).
6. `registerControllersOnce()` →
   `LibXray.registerDialerController(proxy)` +
   `LibXray.registerListenerController(proxy)` —
   hands a JAVA OBJECT to Go.
7. `LibXray.setDNS(proxy, "1.1.1.1:53")` — same.
8. `markStage(core_start_called)`; `invoke(runXray)`.

Forensics (llvm-objdump / nm / javap on the shipped
artifacts — all reproducible from core/xray and the
spike AARs):

- libgojni.so exports **no JNI_OnLoad**. Its JNI
  entry points are name-bound (`Java_libXray_*`,
  `Java_go_Seq_*`). Nothing at load time initialises
  its gomobile Seq support — the EngineProcess
  header's "JNI_OnLoad re-registers go.Seq's
  natives" claim does NOT hold for this artifact.
- The Seq support functions (`go_seq_to_refnum`,
  `go_seq_unwrap`, …) read CACHED globals: the
  `go.Seq` jclass and the `Seq.incRef` /
  `Seq.getRef` method IDs (slots at .bss
  0x20f3a48/58/60 in the arm64 .so). Those globals
  are populated only by the library's own
  `Java_go_Seq_init` (the native behind
  `go.Seq.init()`), whose fatal paths log to logcat
  under tag `go/Seq` ("failed to find method
  Seq.getRef", "Unknown reference: %d", …) and
  abort().
- `go.Seq` <clinit> (javap-verified in both AARs)
  is: loadLibrary(own lib) → init() → Universe
  .touch → new RefTracker. The dex holds ONE
  go.Seq — libbox's — whose <clinit> loads "box".
  EngineProcess forces that <clinit> FIRST in the
  :xray process, so `go.Seq.init()` binds (lazy JNI
  lookup, only libbox loaded) to LIBBOX's
  Java_go_Seq_init. libgojni's Seq globals are
  therefore NEVER populated in this process.
- `Java_libXray_LibXray_registerDialerController`
  is a two-instruction shim: it calls
  `go_seq_to_refnum(env, obj)`, which is
  `CallStaticIntMethod(env, *(0x20f3a48)=NULL,
  *(0x20f3a58)=NULL, obj)` — a tail call through
  the JNIEnv table with a NULL class and NULL
  method ID. Instant native crash: no exception,
  no marker, no failure record. setDNS takes the
  same conversion and would die the same way.
- Plain `LibXray.invoke` marshals only Strings
  (direct JNI string conversion, no Seq globals) —
  the reason pingBatch and every plain invoke
  always worked, on desktop and on device. The two
  AARs' go.Seq Java classes are method-identical
  (only `destroyRef` visibility differs): the Java
  side was never the problem.

Verdict: **step 6, `LibXray.registerDialer
Controller`** — the first Seq-PROXY call — is the
convicted call (step 7 would have been next).
This is precisely the MASQUE v1.1.1 setProtector
failure (core/MASQUE.md §5/§8): a Java→Go proxy
hand-off in a process whose Seq ownership belongs
to another runtime. MASQUE's device-proven cure
(v1.1.3) was to delete the hand-off and protect by
UID routing instead.

Fix (v1.3.2): the registrations, setDNS and the
whole shared-controller machinery are deleted
from XrayVpnService. buildTunnel excludes our own
package in every per-app mode (MasqueVpnService's
branch verbatim: ONLY_SELECTED filters own out of
the allowed list; ALL/EXCEPT_SELECTED add own to
the disallowed list), so the core's outbound
sockets bypass the TUN by UID routing. In-core
name resolution is the generated config's DNS
module (DoH via proxy + pinned hosts + direct
bootstrap — all core-side, no process resolver).
`LibXray.resetDNS` (plain, no-arg) remains on stop
paths as a no-op safeguard. EngineProcess is
unchanged: its load order is exonerated for the
invoke-only surface that remains.

Instrumentation added so this window can never go
dark again: core_start_called moved ahead of the
first libXray call; before/after markers around
every native call in the window (pre/post
_stale_check, pre/post_free_ports, pre_run_xray,
pre_tun2socks); and XrayBridge.captureLogcat —
the main process snapshots this UID's logcat
(logd returns an unprivileged caller only its own
UID's lines; all our processes share the UID) when
an attempt ends abnormally, filters it to
crash/engine lines (fallback: plain tail), saves
filesDir/xray-logcat.txt and surfaces it in the
Details Last-failure card. If the leg still dies
on-device, the trail names the exact call and the
logcat tail holds the native line (look for tag
`go/Seq` / `DEBUG` tombstones first).

## 14. v1.3.6 addendum (2026-12-06) — the traffic "—", convicted in the poll, not the config

Field state on v1.3.5: Forge CONNECTS via Xray (Netherlands
exit, country/IP correct, ping + LOG live) — but hero
Download/Upload sat at "—" even after real browsing. The
v1.3.5 self-healing monitor did not cure it, while the
desktop rig path (real core + app-generated config +
/debug/vars) worked. The v1.3.6 audit split the path in two:

**The config path is EXONERATED — with a test on the
rewritten artifact this time.** The suites assert on
`XrayConfigBuilder.buildConnect(..., metricsPort = 49227)`,
but the phone runs a different string: MainActivity writes
the config with metricsPort = 0 (no metrics block,
placeholder SOCKS port 10808) and XrayVpnService rewrites
it at start (SOCKS port by tag + a conditional
`"metrics": {"listen": …}` put, via org.json round-trip).
That rewrite is now ONE pure unit, `XrayRuntimeConfig.
rewrite`, and XrayTestMain asserts on its output: SOCKS
inbound carries the session port, metrics.listen is
present, stats + the full system policy + DNS module +
routing + outbounds survive intact, and metricsPort = 0
(the allocation-failure shape) yields no metrics block.
The wiring the core receives is identical to the wiring
the rig proved. The config was never the break.

**The break is the POLL, and it is Android-only.**
TrafficMonitor polls `http://127.0.0.1:<port>/debug/vars`
with HttpURLConnection. The manifest carried NO
usesCleartextTraffic and NO networkSecurityConfig, and
the app targets SDK 34 — so Android's default network
security policy refuses cleartext HTTP, and 127.0.0.1 is
NOT exempt from that policy. Every poll on the phone
threw "Cleartext HTTP traffic to 127.0.0.1 not permitted"
before a byte moved; the ticker never saw a body; the
hero gate (trafficAvailable) never opened. The desktop
rig fetches the same URL from a plain JVM, where the
policy does not exist — which is why three releases of
rig proofs could not see it. It also explains the
v1.3.4→v1.3.5 mystery (identical code, "worked" then
"broke"): with the poll dead from the start, the only
variance was which build the user happened to test
first. And it explains why LOG stayed live throughout
(file-based, no HTTP) while traffic never did. Fix:
`res/xml/network_security_config.xml` — base-config keeps
cleartext REFUSED for every host (the posture the v0.9.2
HTTPS fix relies on), with a domain-config permitting
cleartext ONLY for 127.0.0.1 and localhost. Loopback
never leaves the device; the exemption re-opens exactly
the metrics poll and nothing else.

**Belt and braces: the hero no longer depends on the
metrics endpoint at all.** The tun2socks layer (hev)
counts every packet it moves; since v1.3.0 its JNI has
exported `TProxyGetStats` — unused until now. Direction
semantics pinned from the vendored source
(core/tun2socks/hev/src/hev-socks5-tunnel.c): `tx_bytes`
increments in lwip_io_task_entry for packets READ from
the TUN fd (apps → tunnel = UPLOAD); `rx_bytes`
increments in netif_output_handler for packets WRITTEN
to the TUN fd (tunnel → apps = DOWNLOAD). The JNI array
is [txPackets, txBytes, rxPackets, rxBytes]; the pure
`HevStats.map` takes slots 1/3 as (up, down).
XrayVpnService samples it ~1/s while the session runs
and publishes through `XrayBridge.State.hevUpBytes /
hevDownBytes` (`XrayBridge.reportStats` — a locked
read-modify-write of the state file, STARTED states
only, no trail entries, no 1 Hz broadcasts).
TrafficMonitor's Xray loop reads the state file each
pass (the MasqueBridge stats pattern) and feeds the
pure `XrayDualTicker`: core metrics win when they are
fresh AND demonstrably moving; hev takes over when
metrics are dead, stale, or answering without counting;
an idle session shows the fresh source's totals; a
source switch re-baselines (totals from the live source,
zero rates on the switch pass, never negative, never
double-counted — the two accountings, proxy payload vs
TUN wire bytes, are never diffed against each other).

**On-device dependency statement:** the hero's Xray
traffic now depends on the hev counters (always present
when a session runs) with core metrics as the preferred
accounting when provably alive. Neither source involves
the metrics port allocation (getFreePorts returning <2
ports — the one runtime branch the audit could not
exclude from here) nor any HTTP fetch for its data.

Also in v1.3.6 (user rule): during WireGuard/MASQUE
sessions the hero info card has NO PING column
(`InfoCardPolicy.pingColumnVisible` — follows the live
engine + live profile badge, never the selected tab;
the card reflows to COUNTRY | LOG). Disconnected
rendering unchanged.

## 15. v1.4.0 addendum (2026-12-06) — Iran mode completed on the Xray path

§9's v1.2 Iran rule was IP-only and never device-tested;
its stated limits ("no domain bypass on this engine; DNS
still resolves through the proxy path") are now closed:

- **Domain rule.** Xray field rules accept `domain:`
  entries with no geo data files, so the category-ir
  suffix set is inlined as a routing domain rule →
  `direct`, placed BEFORE the ip rule (domain first, then
  IP — the cross-engine order). The list is
  `GeositeIrData.XRAY_RULES`, mechanically derived from
  the sing-box `SUFFIXES` (strip the leading dot, prefix
  `domain:`); the suites assert the derivation is exact,
  so the engines cannot drift. An Iranian domain now goes
  direct BY NAME even when foreign-hosted.
- **Iran DNS.** A third DNS server entry (Iran mode only):
  `{"address": "217.218.127.127", "port": 53, "domains":
  [the same domain: list], "skipFallback": true,
  "finalQuery": true, "tag": "dns-iran"}` — the sing-box
  path's resolver, with the bootstrap entry's tagged-
  server pattern: routing rule 2b sends inboundTag
  `dns-iran` → `direct`. Semantics verified against the
  pinned core sources (app/dns): domain-matching servers
  are prioritised by sortClients regardless of array
  position; `finalQuery` makes a matched name resolve
  through this server ONLY (no DoH fallback — an Iranian
  name cannot come back foreign and route by that IP);
  `skipFallback` keeps the server out of the foreign
  fallback pool; a tagged server's queries carry its tag
  as the session inbound tag (nameserver.go), which is
  what rule 2b matches.
- **Real-core rig (desktop harness, generated config,
  logLevel debug):** the dispatcher's own log shows
  `taking detour [direct]` for aparat.com (domain rule,
  no resolution needed) and for 185.51.201.7 (ip rule),
  and `default route` (proxy) for example.com after a
  DoH lookup via `[dns-module -> proxy]`. DNS queries
  driven through the SOCKS port-53 capture: aparat.com
  → "will use DNS in order: [UDP:217.218.127.127:53]",
  the query exits `[dns-iran -> direct]`, and after the
  (VM-blocked) UDP exchange fails, NO fallback server is
  tried; google.com → "[DOH//cloudflare-dns.com]" via
  `[dns-module -> proxy]`. `testXray` also constructs
  the config. The answers themselves cannot complete
  from this VM (UDP egress blocked; the rig's proxy
  server is a TEST-NET dummy) — the DECISIONS are what
  the rig proves; the on-device protocol is in the
  README's v1.4.0 section.
- **Unchanged:** rule order around the Iran rules
  (module → bootstrap → iran-dns → port-53 capture →
  domain → ip → QUIC block), `IPIfNonMatch` only in Iran
  mode, and Iran OFF output byte-identical to v1.3.6.

## v1.6.0 note — HY2/TUIC sing-box exception

Hysteria2 + TUIC (ROADMAP item 5) sit in the V2Ray section but run
on sing-box, as a narrow protocol exception. This does NOT reopen
sing-box for VLESS/VMess/Trojan/SS: those remain Xray-only under
every stored override, with no fallback and no engine choice
(EngineRouter / ProfileBadges.XRAY_ONLY). HY2/TUIC likewise cannot
be moved onto Xray by a stored override, and XrayConfigBuilder
errors honestly if ever handed one. Their DNS rides the existing
sing-box template (bootstrap server-hostname resolution,
domain-addressed DoH detoured through the proxy, Iran-mode rules);
see README/SPEC v1.6.0 for the audit and phone checks.
