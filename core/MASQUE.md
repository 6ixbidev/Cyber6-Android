# Cyber6 — MASQUE third engine (v1.1): research + integration record

Date: 2026-12-04 · R&D build. Everything below was verified
in-session against the actual artifacts and sources named; errors
are quoted verbatim. Per-transport verdicts are in §5 and are
deliberately conservative: a transport is "proven" only where a
real CONNECT-IP handshake (and, where possible, real traffic)
was observed.

---

## 1. Why a third engine, and what MASQUE is here

The user asked for MASQUE as a third *environment* beside the
V2Ray and WireGuard sections: profiles are not imported — they
are FETCHED from Cloudflare WARP with one tap, in two flavours,
"MASQUE H3" (CONNECT-IP over QUIC/HTTP-3, UDP 443) and "MASQUE
H2" (CONNECT-IP over HTTP/2, TCP 443). This is Cloudflare's own
post-WireGuard WARP transport: the same anonymous device
registration as the v0.9.8 WARP fetch, plus a key-enrollment step
that switches the device to `tunnel_type: masque`, after which
the tunnel authenticates with an ECDSA P-256 keypair via a
self-signed client certificate in the (QUIC or TCP) TLS
handshake, pinned to the endpoint public key returned by the
API.

sing-box has no MASQUE client; Xray-core has none either. The
path is a third Go core, in its own `:masque` process (the
one-Go-runtime-per-process rule from core/XRAY.md §3 applies
unchanged).

## 2. Phase 0 — source / license audit: usque

Reference implementation: **usque** —
https://github.com/Diniboy1123/usque (cloned and read in-session,
HEAD of 2026-12-04).

- **License: MIT** (LICENSE.md, © 2025 Diniboy1123). Compatible
  with Cyber6's distribution plans (GPLv3 release per SPEC):
  MIT code may be vendored into a GPLv3 project; attribution and
  the MIT text are preserved in the vendored tree
  (`core/masque/usque/NOTICE` + the original LICENSE.md).
- **Structure**: a cobra CLI (`cmd/`, `main.go`) over library
  packages that carry the whole protocol:
  - `api/` — `cloudflare.go` (Register / EnrollKey / account
    calls), `masque.go` (PrepareTlsConfig + ConnectTunnel for
    BOTH transports), `tunnel.go` (MaintainTunnel pump over a
    `TunnelDevice` interface, with wireguard-go `tun.Device`
    and songgao/water adapters), plus L4 proxy extras we do
    not ship.
  - `config/` — the on-disk profile shape (`Config` struct:
    private key, endpoint v4/v6 for H3, endpoint H2 v4/v6,
    endpoint pubkey PEM, device id, access token, assigned
    IPv4/IPv6) and endpoint selection.
  - `internal/` — API constants, key/cert generation, QUIC
    config. NOTE: `internal` is importable only from inside the
    module — one more reason to vendor rather than depend.
  - `models/` — registration API payloads.
  - The CONNECT-IP protocol itself lives in the author's fork
    `github.com/Diniboy1123/connect-ip-go` (also MIT — checked
    in its LICENSE), a fork of `github.com/quic-go/connect-ip-go`
    carrying Cloudflare's non-RFC-compliant quirks.
- **Key deps**: quic-go v0.60.0 (+ http3), golang.org/x/net/http2
  for H2, wireguard-go's `tun` package for the device
  abstraction. Go module targets go 1.26.3; our toolchain is
  go1.27.4 — `go build ./...` of the pristine clone succeeds.
- **Decision: VENDOR (fork)**, don't depend. The whole usque
  tree is copied to `core/masque/usque/` (module renamed
  `cyber6.local/usque`), CLI/L4-proxy extras dropped, and a thin
  gomobile package `masquelib` is written against its
  `api`/`config`/`internal`/`models` packages. (The facade must
  live INSIDE the vendored module — `core/masque/usque/masquelib`
  — because Go's internal-package rule only lets
  `cyber6.local/usque/...` code import `.../internal`.) The
  bound AAR is `core/masque/libmasque.aar`; its arm64
  `libgojni.so` (16,875,960 bytes) is renamed `libmasque.so` —
  see §5 for why. This keeps the pinned protocol code
  byte-identical where it matters and immune to upstream churn.

## 3. The MASQUE registration (what the app must do)

Two calls, both against `https://api.cloudflareclient.com`
(headers mirror the official Android client: `User-Agent:
WARP for Android`, `CF-Client-Version: a-6.35-4471`; API version
path `v0a4471` — newer than the v0a2158 the WireGuard fetch
uses; the /reg shape is the same family):

1. **Register** — `POST /v0a4471/reg` with the wgcf-style body
   (`key` = a THROWAWAY random 32-byte base64 string,
   `key_type: "curve25519"`, `tunnel_type: "wireguard"`, random
   hex serial, model, locale, tos timestamp). Response:
   `AccountData` with `id` and a bearer `token`. The WireGuard
   key is a decoy — MASQUE never uses it (usque generates it
   randomly and discards it).
2. **Enroll** — generate an ECDSA P-256 keypair; `PATCH
   /v0a4471/reg/{id}` with `Authorization: Bearer <token>` and
   `{key: base64(PKIX DER of the EC public key), key_type:
   "secp256r1", tunnel_type: "masque"}`. The response's
   `config` now carries everything the tunnel needs:
   - `interface.addresses.v4` / `.v6` — the assigned tunnel IPs
   - `peers[0].endpoint.v4` = `"162.159.198.1:0"` (strip the
     dummy `:0` → H3 endpoint IP), `.v6` = `"[2606:4700:…]:0"`
   - `peers[0].public_key` — the endpoint's ECDSA public key
     (PEM-encoded PKIX; pinned in the TLS handshake)
   - H2 endpoints are NOT in the response: the H2 service lives
     on a different anycast address, `162.159.198.2` (usque's
     built-in default, overridable per profile).

The profile the app stores is exactly usque's `config.Config`
JSON (private key base64 SEC1 DER, endpoints, endpoint pubkey,
device id, access token, assigned IPs) plus the chosen
transport. The access token is stored because re-enrollment /
account calls need it; it is a bearer credential for the
anonymous device account only.

## 4. The tunnel (per transport)

Common: TLS config from `api.PrepareTlsConfig` — client cert =
self-signed cert over the enrolled P-256 key (24 h validity,
regenerated per connect), SNI `consumer-masque.cloudflareclient.com`,
`InsecureSkipVerify` + explicit pinning of the endpoint's
public key (VerifyPeerCertificate). CONNECT-IP request to the
URI template `https://cloudflareaccess.com` with protocol
`cf-connect-ip`.

- **H3**: QUIC (quic-go) over UDP 443 to the endpoint IP,
  HTTP/3 with datagrams enabled (+ the legacy
  SETTINGS_H3_DATAGRAM_00 0x276 the official client still
  sends), `connectip.Dial`. QUIC connection ID length 20 (the
  backend otherwise occasionally closes with
  PROTOCOL_VIOLATION). Packets then flow as CONNECT-IP
  datagrams.
- **H2**: TCP 443 to the H2 endpoint IP, TLS ALPN `h2`, then
  CONNECT-IP over HTTP/2 extended CONNECT with capsules
  (`connectip.DialH2`), with the extra request headers
  `cf-connect-proto: cf-connect-ip` and `pq-enabled: false`.
  usque's H2 client honours proxy environment variables and
  pins dialling to the chosen endpoint IP.

On Android the packet device is the VpnService TUN fd:
wireguard-go's `tun.CreateTUNFromFile` (the same pattern as
Xray's fd handoff, core/XRAY.md §4 — WE build the tunnel with
VpnService.Builder incl. the per-app lists, the Go side only
reads/writes packets). usque's `MaintainTunnel` supervisor
reconnects on failure and pumps TUN ↔ CONNECT-IP both ways;
traffic counters are ours (byte counts in the pump wrapper).

Socket protect on Android: the MASQUE sockets (QUIC UDP socket,
H2 TCP dials, and the registration HTTP calls made from the
:masque process) must bypass the tunnel they create. The
vendored lib exposes a protect hook (a `net.Dialer.Control` /
ListenPacket control + an http.Transport dial override) that
the Kotlin service backs with `VpnService.protect(fd)`.

## 5. The three-runtime loading problem (found in Phase 3)

Shipping a THIRD gomobile core surfaced a latent defect in the
v1.0 Xray integration — recorded here because v1.1's build had
to solve the same problem for MASQUE, and the same fix pattern
is applied to the Xray services.

Facts (all verified in-session with javap/dexdump/nm):

- Every gomobile AAR ships the same `go.*` support classes; the
  single shared `go.Seq` class's static init calls
  `System.loadLibrary(<name>)` — "box" in libbox's copy, "gojni"
  in libXray's and in a stock gomobile bind — and the .so's
  JNI_OnLoad registers the `go.Seq` natives (the ref-tracking
  bridge every generated class and every Java-implemented
  callback interface goes through) against ITS Go runtime.
- One dex can hold only one `go.Seq` (d8 rejects duplicates),
  so the build keeps libbox's copy (loads "box") and strips
  `go/*` from the other jars (v1.0 did this for libXray).
- Consequence for v1.0 as shipped (verified in the v1.0 APK's
  dex: the only loadLibrary string is "box"): in the `:xray`
  process, touching libXray classes initialises libbox's Seq,
  loads **libbox.so**, and binds Seq to the libbox runtime —
  but `libXray.LibXray`'s own natives live in libgojni.so, which
  nothing ever loads there. First Xray use on a real device is
  therefore expected to fail with UnsatisfiedLinkError. (v1.0's
  validation was desktop testXray + compile — exactly the gap
  its own report flagged as "only the phone can prove".)

v1.1's scheme (deterministic load order, per engine process,
implemented in MasqueVpnService / MasqueFetchService and —
same pattern — XrayVpnService / XrayPingService):

1. Force `go.Seq` to initialise (`Class.forName("go.Seq")`):
   libbox.so loads, Seq binds to the libbox runtime.
2. `System.loadLibrary(<engine lib>)`: the engine .so's
   JNI_OnLoad registers its generated classes AND re-registers
   `go.Seq`'s natives against the ENGINE runtime
   (RegisterNatives replaces existing bindings — standard JNI
   semantics). From here, every Seq proxy/ref in this process
   talks to the engine runtime, consistently.
3. Only then touch the engine's generated classes. The other
   engines' classes are never touched in this process (the
   Cyber6App guard generalises: libbox setup runs only in the
   main process).

The MASQUE .so is renamed `libgojni.so` → `libmasque.so` in
the AAR (a gomobile .so is file-name-agnostic — its JNI_OnLoad
registers by class name; libbox.so itself is a renamed gomobile
output), so the APK's lib/arm64-v8a/ holds libbox.so,
libgojni.so (Xray) and libmasque.so side by side.

Residual risk, stated plainly: the RegisterNatives-overwrite
ordering is standard JNI, but the full sequence is only
provable on a device. If it fails, it fails LOUDLY: the first
engine call throws, the service reports ERROR with the linkage
message, and the hero shows it — no silent hang, no fake
"connected". The on-device steps in the README v1.1 section
test exactly this first.

## 6. Phase 1/2 verdicts (the spike, 2026-12-04)

Spike: `~/workspace/masque-tmp/spike` (throwaway; imports the
pristine usque module's api/config/models packages; the three
internal helpers re-implemented locally because Go's internal
rule forbids importing them cross-module).

**Phase 1 — REGISTRATION: PROVEN on the VM.** One real
registration + enrollment via the egress proxy:
`POST /v0a4471/reg` → HTTP 200 (free account), `PATCH
/v0a4471/reg/{id}` (MASQUE enroll) → HTTP 200 with
`tunnel_type=masque, key_type=secp256r1`. Response shape exactly
as §3 documents: assigned `172.16.0.2` + a `2606:4700:110:…`
v6, endpoint v4 `162.159.198.2:0` (this registration drew .2;
.1 also occurs), endpoint v6 `[2606:4700:103::2]:0`, endpoint
ports list headed by 443, peer public key a 178-char PEM,
`client_id` present. The throwaway config was deleted after
the Phase 2 attempts.

**Phase 2 — H2 TUNNEL: INCONCLUSIVE on the VM.** One attempt
through the VM's egress HTTP proxy (usque's H2 client honours
proxy env vars) timed out at the 25 s context deadline while
sending the CONNECT-IP request
(`failed to dial connect-ip over HTTP/2: … Connect
"https://cloudflareaccess.com": context deadline exceeded`).
The proxy path stalls on the CONNECT to the MASQUE origin —
this neither proves nor disproves H2: the same client code is
upstream usque's production H2 path, and the failure sits in
the VM's proxy, before any Cloudflare response. A direct-TCP
retry and the H3 attempt were NOT run: a permission request
for the follow-up network call went unanswered (user offline)
and was not retried. Per-transport status:

- **H3**: VM-unprovable by construction (UDP egress blocked)
  → **on-device test required** (steps in README v1.1).
- **H2**: VM attempt blocked in the egress proxy →
  **on-device test required** (steps in README v1.1).

Both transports are integrated (the code paths are usque's own,
not rewrites); the app surfaces the core's real error when a
connect fails, so the device test is decisive and honest.

## 7. Phase 5 — endpoint scanner: MEANINGFUL, shipped

Endpoint pinning is a first-class part of the profile (H3:
`endpoint_v4`, H2: `endpoint_h2_v4`), and different anycast IPs
genuinely differ in reachability/latency (the registration
itself assigns .1 or .2 variably; the H2 service defaults to
.2). So MASQUE profiles get a scanner in the WG scanner's
style: candidates = the profile's current endpoint, the
well-known anycast addresses 162.159.198.1 / 162.159.198.2,
and the DNS answers for `consumer-masque.cloudflareclient.com`
(deduped, capped at 12); the test is a REAL MASQUE handshake
(masquelib `Probe`: full TLS + CONNECT-IP, success = HTTP
200) run in the `:masque` process; responders only, ranked by
delay; tap writes the IP into the profile's endpoint field
for its transport. Like the WG scanner it refuses to run while
any VPN is connected (probe sockets are unprotected and would
measure through the live tunnel).

## 8. v1.1.1 addendum (2026-12-04) — the on-device verdicts

The user tested v1.1 on a real device. Fetch/import worked;
two defects were reported and are fixed in v1.1.1.

### 8.1 Connect was a silent no-op — root cause

Symptom: select a fetched MASQUE profile, tap Connect, and
NOTHING happens — no state change, no error, no toast.

Trace (every main-process step re-verified against the shipped
sources): `toggleConnect` resolves the MASQUE selection via
`heroSel()` (page 2 → `selectedIdMasque`), `EngineRouter`
returns MASQUE for the badge, the config file is written,
`pendingMasqueProfile` is set, `VpnService.prepare()` is null
(consent already held), and `startVpnService()` issues
`startForegroundService(MasqueVpnService, ACTION_START)`.
Every early return on that path toasts or is unreachable for a
MASQUE selection. Inside the service, `report(ST_STARTING)` is
the first statement of `startMasque` — so had `onStartCommand`
ever run, the hero would at minimum have shown CONNECTING.
It never did, and no state file was ever written (a later
`reconcileMasqueState()` on resume would have surfaced one).
**The attempt therefore died inside the service's creation,
before its first report.**

The one call in that window that nothing else in the MASQUE
feature exercises is in v1.1's `MasqueVpnService.onCreate`:

```kotlin
EngineProcess.loadMasqueRuntime()
Masquelib.setProtector(protectImpl)   // ← died here
```

`setProtector` is the first **gomobile Seq-proxy-bridge** call
in the `:masque` process: it hands a Java object (the
`Protector`) INTO Go, which must create a Go-side proxy through
`go.Seq`'s ref bridge. That bridge is exactly the part of the
§5 scheme that rests on an assumption — that libmasque.so's
JNI_OnLoad re-registers `go.Seq`'s natives against the MASQUE
runtime after libbox's copy spent its static init. The fetch
path never tests that assumption: `Masquelib.register()` passes
only strings/longs (copied via JNI, no proxy bridge), which is
why registration worked on the same device, in the same
process, minutes earlier, while the VPN service — whose
onCreate crossed the proxy bridge before reporting anything —
died silently. A native-side death (crash/hang in the bridge)
produces no Java exception, so v1.1's `catch (Throwable)` →
`loadError` → ST_ERROR safety net never fired; and the main
process compounded it architecturally: **it set no optimistic
state on tap and ran no watchdog**, so "the service never
reported" was indistinguishable from "the user never tapped".
That combination — an unproven bridge call placed before the
first report, behind a fire-and-forget start with no
confirmation loop — is the root cause, in plain terms.

v1.1.1 fix, in depth:

- `MasqueVpnService.onCreate` now ONLY loads the runtime (the
  XrayVpnService structure — its controller registration has
  always lived in the start worker thread, after
  `report(ST_STARTING)`, inside the error-reporting try/catch).
  `setProtector` moved to exactly that position in
  `startMasque`. If the bridge call still fails on some device,
  it now fails AFTER a STARTING report, inside a catch that
  reports ST_ERROR with the real message.
- The main process no longer waits passively: a MASQUE Connect
  tap sets an optimistic CoreState CONNECTING immediately and
  arms a two-stage watchdog (see README v1.1.1). MasqueBridge
  reports carry a `reportedAt` stamp so only a FRESH report
  counts as a sign of life. No report in 5 s → visible ERROR
  ("MASQUE service did not respond"); still STARTING at 45 s
  (masquelib's connect timeout is 30 s) → visible ERROR. A late
  STARTED still recovers the hero from a fired watchdog.
- The MASQUE fetch shared the swallow pattern (startService +
  passive broadcast wait): it now times out at 60 s, restoring
  the import sheet with an error toast. (The v0.9.8 WARP fetch
  shares the pattern and was deliberately left unchanged —
  outside this fix's scope, noted here for the record.)

Residual honesty: without a device in the build environment,
the precise native failure inside the v1.1 onCreate (crash vs
hang in the proxy bridge) cannot be reproduced here. What
v1.1.1 guarantees by construction is that the CLASS of failure
— a MASQUE attempt producing no visible outcome — is gone:
every tap now yields CONNECTING within the same frame and a
concrete result (connected, the core's error, or a watchdog
error naming the silence) within seconds.

### 8.2 Scanner candidates collapsed to 2 — evidence and fix

The v1.1 set was {current endpoint, 162.159.198.1,
162.159.198.2} ∪ DNS(`consumer-masque.cloudflareclient.com`).
DoH queries against Cloudflare's own resolver (2026-12-04):

- `consumer-masque.cloudflareclient.com` A and AAAA: **no
  Answer section** (SOA authority only) — the name is SNI-only
  (it exists to be the TLS SNI / cert name, §4), so system
  resolution yields nothing and `resolved` was empty.
- `engage.cloudflareclient.com`: A = 162.159.192.1, AAAA =
  2606:4700:d0::a29f:c001.

With `resolved` empty and the current endpoint always one of
the anycast pair, dedup left exactly 2 — matching the user's
report precisely. The v1.1.1 set (MasqueProfile.candidates):
the active endpoint; ALL FOUR stored endpoint fields (both
transports × both families — the other transport's IP and the
assigned v6 included); the anycast pair; the v6 sibling of the
assigned v6 (enrollment pairs ::1/::2 exactly like .1/.2 —
§6's sample drew v4 .2 with v6 2606:4700:103::2); and DNS
answers (v4+v6) for BOTH hosts above. The scanner UI shows
"Candidates: N". A typical fetched profile now tests ~5 unique
IPs ({198.1, 198.2, its v6 ::1/::2 pair, 162.159.192.1,
2606:4700:d0::a29f:c001}, modulo dedup) — stated plainly:
**the MASQUE anycast universe is genuinely this small**; the
set was broadened to everything legitimate, not padded. Every
candidate still faces the real handshake; non-MASQUE addresses
(e.g. the engage pair, which is WARP's WireGuard anycast) can
only appear in results if they actually answer CONNECT-IP.

Applied IPv6 winners are stored in the profile's active
endpoint slot (endpoint_v4 / endpoint_h2_v4): masquelib
`ParseIP`s that slot family-agnostically for both Probe and
Start, so a probe result predicts connect behaviour exactly.

### 8.3 Manual scan start (both scanners)

User directive: entering a scanner page must not auto-start.
Both ScannerActivity (WG) and MasqueScannerActivity now open
idle on a «Start scan» button; refusals are pre-shown in the
status line; Stop/Rescan semantics after the tap are unchanged
(the WG scanner's v0.9.7 candidate generation is untouched).

## 9. v1.1.2 addendum (2026-12-04) — connect, for real this time; scanner goes range-based

### 9.1 The v1.1.1 connect flow's exact defects

User retest of v1.1.1: tap Connect on a MASQUE profile → the
hero enters CONNECTING and spins INDEFINITELY, and the Android
VPN key icon NEVER appears in the status bar. Two facts, two
defects:

**Defect 1 — establish() sat behind the Go bridge calls.**
The v1.1.1 worker's exact order was:

```
report(ST_STARTING)
Masquelib.setProtector(protectImpl)   // first Seq-PROXY-bridge call
Masquelib.isRunning()
read config file; MasqueProfile.parse (pure Kotlin)
buildTunnel() -> Builder.establish()  // <- the TUN, the key icon
Masquelib.start(content, fd)          // blocking, bounded at 30 s
```

§8's fix had moved `setProtector` out of onCreate and behind
the STARTING report — but it still ran BEFORE establish().
`setProtector` is the one call that hands a Java OBJECT into
Go through the gomobile Seq proxy bridge (the §5 rebinding
assumption). Everything else the feature does with masquelib
passes strings/longs only — which is why registration (fetch)
and the scanner's probes worked on the same device while the
VPN service did not: neither ever crosses the proxy bridge.
On the user's device that call does not return (and does not
throw — a native-side wedge produces no Java exception), so
the worker never reached establish(): no TUN interface, no
key icon, no traffic — and no error either, because the only
error path was the SAME worker's try/catch → ST_ERROR, which
code wedged inside a native call can never reach. The precise
native failure inside the bridge remains unreproducible
without a device (same honesty caveat as §8); what is proven
by the symptom pair (STARTING shown, icon absent) is exactly
WHERE the worker stopped: after the report, before establish.

**Defect 2 — why the 45 s UI watchdog produced nothing.**
v1.1.1's watchdog was two one-shot `handler.postDelayed`
runnables token-checked against the attempt. As designed it
should have fired stage 2 at +45 s — but it was fragile in a
way the code review missed: `onDestroy` calls
`handler.removeCallbacksAndMessages(null)`, so ANY activity
recreation during the attempt (rotation, theme/locale change,
MIUI's aggressive activity handling) silently discarded both
runnables, and nothing anywhere re-armed them. Combined with
Defect 1 there was also no SERVICE-side deadline at all: the
only bounded actor was masquelib.Start's 30 s internal
timeout, sitting behind the wedge, unreachable.

**The v1.1.2 fix, in depth:**

- **Order**: the worker now does loadError → read config →
  parse → **buildTunnel()/establish() FIRST** → setProtector →
  stop-if-running → `Masquelib.start`. Every masquelib call now
  happens after the Android VPN is fully established, so the
  key icon appears within the first seconds of CONNECTING
  regardless of what Go does next.
- **Service-side connect deadline (35 s)**: `startMasque` arms
  an independent deadline thread BEFORE the worker starts. If
  STARTED has not been reported by the deadline, the thread
  tears the attempt down itself: it reads the core's last
  error (below) on a scratch thread with a 2 s latch (the read
  must not be able to hang the deadline), stops the Go side,
  closes the TUN, reports ST_ERROR with that error — or
  "MASQUE handshake timed out (35 s)" when the core has none —
  and stops the service. If the start worker never settled
  (wedged natively), the `:masque` process is killed 500 ms
  after the report, so the next attempt gets a clean runtime
  instead of a deadlocked one. The deadline thread is also why
  the error can surface even when the worker thread is the
  thing that is stuck.
- **The core's last concrete error now exists**: usque's
  supervisor only LOGGED failed connect attempts (the
  OnDisconnectFn callback fires only after a successful
  connect). A minimal vendored patch adds
  `MaintainTunnelConfig.OnConnectErrorFn`, invoked on every
  ConnectTunnel failure and every non-200 CONNECT-IP response;
  masquelib records it (plus disconnect errors) in a `lastErr`
  atomic, `Start`'s 30 s timeout message now prefers it, and a
  new `LastError()` export exposes it to the service deadline.
  Supervisor semantics are otherwise unchanged — and since a
  timed-out Start cancels the supervisor context, infinite
  retry now only ever happens AFTER a first successful
  connect, never during the initial one.
- **UI watchdog rebased on the attempt start**: the two
  one-shot runnables are replaced by a self-reposting 1 s tick
  that computes elapsed = now − masqueAttemptAt for BOTH
  stages. Report stamps play no part: STARTING reports can ack
  stage 1 (5 s, "service did not respond") but can never
  postpone stage 2 (45 s, "connect timed out"). The attempt
  start is persisted (ui prefs `masque_attempt_at`);
  `onResume` restores it and re-arms the tick after a
  recreation, with the original start time, so the deadline
  survives the exact hole Defect 2 fell through.

### 9.2 The scanner goes range-based (user evidence)

The user supplied 11 screenshots from another WARP app
("PingNG") showing its MASQUE/H2 endpoint scan: **42 reachable
endpoints**, all with real pings (113–189 ms). Reduced:

- IPs: 162.159.198.88, .104, .238, .246 and 162.159.199.87,
  .146, .170 → ranges **162.159.198.0/24 + 162.159.199.0/24**
- Ports: **443, 500, 1701, 4443, 4500, 8095, 8443** (all seven
  observed answering)

This directly refutes §8.2's "the MASQUE anycast universe is
genuinely this small": that conclusion was drawn from the
ENROLLMENT endpoints (the API assigns .1/.2) — but the MASQUE
service in fact answers across both full /24s on seven ports.
The user ordered the scanner rebuilt on the WireGuard model,
48 candidates per run, and v1.1.2 does exactly that:

- `ScanCandidates.masque`: strict round-robin across the 14
  (range × port) combos (quotas 3–4, random host part, no seed
  IPs — the sampler is the WG one, generalised to a ports
  parameter), exactly 48 per run, the profile's current
  endpoint pinned first.
- Custom-ranges field on the MASQUE scanner screen: same UX
  and persistence pattern as the WG scanner's (ScanPrefs,
  `masque_custom_ranges` key, saved on scan start + onPause).
  Non-empty content REPLACES the built-ins; CIDRs/bare IPs join
  the rotation on all 7 ports; a typed `ip:port` entry is
  pinned and tested on its stated port only (the WG Generic
  rule).
- §8.2's candidate machinery (stored fields + DNS answers) is
  gone from the scan path; `MasqueProfile.candidates` remains
  only as tested legacy code.

### 9.3 Probe port parameterisation + port in the profile

The endpoint is now ip:port end-to-end:

- **Probe**: masquelib's `Probe(profileJSON, endpoint,
  timeoutSec)` now takes "ip" or "ip:port" ("[v6]:port" for
  IPv6). The port is resolved in exactly ONE place —
  `profile.endpoint()` in masquelib: override port > stored
  per-transport port > 443 — and lands in the TCPAddr/UDPAddr
  that usque dials verbatim: H2's `newHTTP2Client` dials
  `endpoint.String()` in both its direct and proxy branches,
  and the H3 path dials the UDPAddr via quic.Transport. The
  only other "443" literals in the vendored tree are the
  CONNECT-URI authority default in the H2 proxy branch (the
  request's authority, not the dial target) — not probe-path
  hardcodes. Probes run on a 4-worker pool in
  MasqueFetchService (48 sequential handshakes at up to 6 s
  each would take minutes; each Probe builds its own TLS
  config/transports, so overlap is safe).
- **Profile**: two new optional fields, `endpoint_port` (H3)
  and `endpoint_h2_port` (H2), ints, absent/0 = 443 — profiles
  fetched before v1.1.2 are byte-identical in behaviour.
  Applying a scan result writes ip AND port into the ACTIVE
  transport's pair of fields; `Masquelib.Start` resolves the
  stored port through the same `profile.endpoint()`, so
  connect dials exactly the ip:port the probe proved. The
  connect path therefore consumes the scanner's ip:port with
  no extra plumbing (MasqueVpnService passes the stored profile
  JSON to Start verbatim). Result rows, the scanner header, the
  profile card detail line and the Details page all show the
  endpoint WITH its port.
- Go-side coverage: `TestEndpointPorts` in masquelib_test.go
  (stored port per transport, override wins, bare-IP fallback
  to the stored port, bracketed/bare IPv6, 443 default,
  LastError empty at rest) — passing, alongside the JVM suites
  (MasqueTestMain 109 checks incl. the round-robin asserts
  across 5 seeds).

## 10. v1.1.3 addendum (2026-12-04) — the bridge is removed; failures get stage markers

### 10.1 The v1.1.2 on-device verdict

User retest of v1.1.2: tap Connect on a MASQUE profile → the
Android VPN key icon APPEARS, then DISAPPEARS after ~2 s; no
connection. Compare the three builds' symptoms:

- v1.1: nothing at all (death inside onCreate, before the
  first report — §8).
- v1.1.1: CONNECTING forever, icon never appears (death after
  the STARTING report, before establish() — §9.1).
- v1.1.2: icon appears, dies ~2 s later (death AFTER
  establish(), in what follows it).

Each fix moved the death one step later, and the step that
follows establish() in the v1.1.2 worker is the masquelib
block, whose first call was `Masquelib.setProtector` — the one
remaining gomobile Seq-PROXY-bridge call (a Java object handed
into Go). The correlation across all three builds is exact:
every MASQUE operation that passes only strings/longs across
the bridge (Register, Probe — used by the working fetch and
scanner) works on the user's device; every attempt that
crossed the proxy bridge died, at whichever point the bridge
call happened to sit. (As before, the precise native failure
cannot be reproduced in the build environment; but at this
point the suspect list has one name on it.)

A second v1.1.2 defect compounded the report: whatever error
the attempt eventually produced did not reliably STAY on the
hero — the reconcile path let a trailing STOPPED/STARTING
report for the dead attempt reset CoreState to idle, so even a
correctly-reported error could be gone by the time the user
looked. The user therefore still could not tell us where it
dies. v1.1.3 fixes both the suspect and the visibility.

### 10.2 Workstream A — the protect bridge is removed entirely

The protector existed for one reason: the TUN captures the
app's own traffic, so masquelib's endpoint sockets would loop
into the tunnel unless marked with VpnService.protect().
v1.1.3 makes that unnecessary STRUCTURALLY instead of
bridging it:

- MasqueVpnService.buildTunnel now ALWAYS excludes the app's
  own package from the TUN. Per mode:
  - ALL (no lists): Builder gets
    addDisallowedApplication(own package).
  - EXCEPT_SELECTED: the disallowed list is the user's picks
    PLUS our package.
  - ONLY_SELECTED: an allowed list is exclusive by
    construction — our package is simply never added to it
    (PerAppSelection.cleaned() already filters OWN_PACKAGE out
    of the user's picks, and includePackages() returns null
    for an empty selection, which lands in the disallowed
    branch above). Verified per mode in code: there is no mode
    in which our UID is inside our own TUN.
  Android routes by UID, so every socket the :masque process
  opens — MASQUE endpoint connections, registration HTTP, DNS —
  bypasses the tunnel by construction. No protect() calls
  exist anywhere in the MASQUE path.
- masquelib: the `Protector` interface and `SetProtector`
  export are DELETED (clean removal; the AAR was rebuilt, no
  stub kept). The generated Java API is now exactly
  register/start/stop/isRunning/stats/probe/lastError —
  primitives and strings only (verified in the rebuilt AAR's
  classes.jar: no Protector class, no Seq proxy classes).
- api package: `SocketProtector` and its Control wiring are
  deleted (api/protect.go now documents the removal and returns
  a nil Control; the QUIC socket is a plain net.ListenUDP).
  Call sites in masque.go are untouched.
- AUDIT for other Java→Go callbacks in the MASQUE path:
  the protector was the ONLY one. MasqueFetchService crosses
  with register(String) and probe(String,String,long) only.
  masquelib's remaining Go-internal interfaces (TunnelDevice,
  the counting device) never cross JNI.
- Go-side hardening that came with it: Start/Register/Probe
  recover() panics into LastError + an error return; the
  MaintainTunnel goroutine has its own recover, delivering a
  supervisor panic to Start's select as the attempt's error
  immediately (previously Start would have waited out its
  30 s timeout — or the process would simply have aborted);
  and every failed export records its reason in the lastErr
  atomic BEFORE returning, so LastError() read by the service
  deadline always has the failing call's own words.

### 10.3 Workstream B — stage markers + sticky error + failure record

MasqueBridge state reports now carry a `stage` field, and the
service advances it SYNCHRONOUSLY (MasqueBridge.markStage /
report — the state file write is a FileOutputStream write +
fd.sync(), serialised on a bridge lock) at each step:

```
service_started     report(ST_STARTING) in startMasque
tun_established     after Builder.establish() returns
go_start_called     immediately before Masquelib.start(...)
go_start_returned   after start() returns without throwing
tunnel_up           carried by the report(ST_STARTED)
```

If the :masque process dies natively mid-step, the last
marker is what the state file holds. Consumers:

- The UI watchdog's stage 2 (45 s from the attempt start)
  reads the on-disk marker and its error becomes
  "MASQUE died at stage: <marker>" (S.masqueDiedAtStage)
  instead of the generic connect-timeout string. (Stage 1 —
  the service never reported at all — keeps its own message:
  by construction no marker can exist for it.)
- Every ST_ERROR report also writes the durable
  LAST-FAILURE record (filesDir/masque-last-failure.json:
  profile id/name, stage, error, time) inside the same
  bridge call; the watchdog writes it too when IT declares
  the failure (the dead-service case, where no report ever
  came). Later transitions never overwrite it — only the
  next failure does.
- The profile's Details page shows a "Last failure" section
  (stage + error rows, both tap-to-copy, plus the time) when
  the record's profile id matches — the user can now report
  the exact death point and the core's exact error.
- STICKY ERROR in MainActivity.applyMasqueState: while
  CoreState is ERROR for the MASQUE engine, ST_STARTING /
  ST_STOPPING / ST_STOPPED reports are ignored (they can only
  belong to the dead attempt or a stale file — a NEW attempt
  passes through armMasqueAttempt's setStarting first, which
  leaves ERROR before its service reports can arrive). A late
  ST_STARTED still recovers the hero, and a fresher ST_ERROR
  still replaces the message. This closes the v1.1.2 hole
  where a real error could be silently overwritten back to
  "Not connected".
- The start worker's catch widened from Exception to
  Throwable: a linkage Error out of a masquelib call now
  becomes an ST_ERROR carrying the current stage instead of a
  dead thread (the deadline thread remains the backstop for a
  true native wedge).

### 10.4 What v1.1.3 does NOT change

TUN-first order, the 35 s service connect deadline, the
attempt-start-based 1 s UI watchdog (both stages), the
range-based scanner and ip:port plumbing, manual scan start,
per-family selection, stats. The sing-box and Xray engines
are untouched — including their own (working) controller/
protector bridges, which are a different mechanism in
different processes and have never shown this failure.

### 10.5 Validation

- Go: `go build ./...`, `go vet`, `go test ./...` green,
  incl. new TestFailuresRecordLastError (failed Start/Probe/
  Register record LastError before returning; no panics on
  garbage input).
- AAR rebuilt with gomobile (sagernet fork, -javapkg=masque):
  classes.jar contains no Protector/proxy classes; libmasque.so
  16,865,168 B (was 16,880,112 B with the bridge).
- JVM suites: MasqueTestMain 122/122 (13 new checks: state
  encode/decode round-trip preserving stage + error +
  reportedAt, legacy pre-v1.1.3 state files without a stage
  key decode to STAGE_NONE, five distinct stage constants,
  last-failure record round-trip + sparse-record defaults);
  XrayTestMain 67/67; ScanTestMain, WarpTestMain,
  BatchTestMain, SubTestMain, TestMain all green.
- APK: versionCode 29 / 1.1.3, apksigner verified (same
  debug cert f6b8179a…df478), all three .so present, DEX
  contains zero "setProtector" references.

## 11. v1.2 addendum (2026-12-04) — Iran mode via complement routes; auto-scan

- **Iran mode on this engine is route arithmetic, not
  rules.** `MasqueVpnService.buildTunnel` (flag arrives as
  the `EXTRA_IRAN_MODE` intent extra — this process never
  reads the setting from its own prefs cache): with the mode
  ON, the Builder adds NO default v4 route; instead it adds
  `IranRoutes.tunnelRoutesV4` — the complement of the bypass
  set (SagerNet geoip-ir CIDRs + private ranges). Destinations
  with no route simply never enter the TUN = direct.
  Numbers (shipped data, JVM-verified incl. a 50k-address
  no-leak sweep): exact complement 8,222 routes → pruned to
  2,500 by gated greedy merging; a merge may cross ≤512
  bypass addresses, so no Iranian allocation of /23 or larger
  can be swallowed into the tunnel; ≈0.84M Iranian addresses
  in sub-/23 allocations stay tunnelled (safe direction —
  they still work, via the tunnel). The endpoint connection
  itself is unaffected: it is opened by our own UID, which
  the Builder always excludes from the TUN.
- **IPv6 stays fully routed in Iran mode** (`::/0` as
  before): the Iranian v6 complement measures ~4,400 routes
  exact, and pruning it to a sane count would swallow a
  third or more of the Iranian v6 space into the tunnel.
  Iranian v6 destinations therefore use the tunnel in
  MASQUE sessions (no breakage; domestic traffic is
  overwhelmingly v4). The sing-box and Xray engines bypass
  Iranian v6 properly (rule-set / CIDR rules, no route-count
  constraint).
- **Auto-scan (Feature B) reuses this file's probe
  protocol unchanged** — MainActivity writes the same
  probe-request file and harvests the same progress/done
  broadcasts when the auto-scan toggle is ON (see SPEC item
  24). The probe has no cancel action; a connect-time cap
  just stops harvesting and connects with what answered.

## 12. v1.4.0 addendum (2026-12-06) — Iran mode: exact complement; IPv6 left direct

- **The v1.2 pruning is removed.** `IranRoutes.
  tunnelRoutesV4` is now the EXACT complement of the
  bypass set — 8,222 routes, no merging — so no Iranian
  and no private address is tunnelled, matching the
  other engines' destination set exactly. Suites assert
  it three ways: per-CIDR boundary probes over the full
  IranData set (first/last/interior of all 1,780 v4
  CIDRs + private ranges: all bypassed, none tunnelled),
  the partition identity (bypass 603,548,158 + tunnel
  3,691,419,138 = 2^32), and a 50k-address XOR sweep.
  Cost: TUN establish in Iran mode installs ~8.2k routes
  — a one-time per-connect cost, accepted for exactness.
- **IPv6 in Iran mode: no v6 route is installed at
  all** (and the v6 DNS server is skipped). §11's
  behaviour — ::/0 kept routed — silently tunnelled
  Iranian v6, the one outcome Iran mode exists to
  prevent; the exact v6 complement would add 4,597
  routes on top of the 8,222. So MASQUE Iran mode
  leaves IPv6 on the physical network: Iranian v6
  direct (the promise holds), foreign v6 also direct
  in this mode (documented tradeoff, never a silent
  tunnel). Outside Iran mode ::/0 routes as before.
  DNS in Iran mode stays 1.1.1.1/1.0.0.1 — foreign IPs,
  so queries ride the tunnel and the returned Iranian
  IPs then route direct by the complement.
