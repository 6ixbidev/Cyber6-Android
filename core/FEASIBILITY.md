# Cyber6 Core Feasibility Spike — sing-box + AmneziaWG for Android, built on this VM

Date: 2026-12-03 · RESEARCH/TEST ONLY — no app source was modified.
All claims below come from commands actually run in this session; errors are quoted verbatim.

---

## ADDENDUM (2026-12-03, v0.4.1) — core upgraded to lx 1.14.7

The §2 table needs one correction and the core has since been upgraded:

- **The active sing-box-lx repo is `Leadaxe/sing-box-lx`, not
  `helloworld1479/sing-box-lx`.** The helloworld1479 fork (what the
  spike cloned) is based on upstream **1.13.13** and has no VLESS
  Encryption. Leadaxe's repo carries the tagged release line
  (`v1.14.0-lx.18` added SPEC 032 VLESS `encryption`; AWG `with_awg`
  is a standing feature there too).
- **v0.4.1 core = Leadaxe/sing-box-lx tag `v1.14.7-lx.47`** (commit
  `2f7fdbd`), cloned to `~/workspace/spike-tmp/sing-box-lx-114/`,
  built with the §6 recipe. Desktop binary passes `sing-box check`
  for the AWG samples and the new VLESS-Encryption samples
  (`build-core/samples/vless-enc*.json`, fake keys). AAR bind
  succeeded: `core/spike/libbox.aar` is now the 1.14.7 build
  (53.9 MB; versioned copy `libbox-1.14.7-lx47.aar`; the 1.13 spike
  AAR is preserved as `libbox-1.13.aar`).
- **Workaround #5 (new):** the bind's javac step fails on the 1.14
  tree with `unmappable character (0xE2) for encoding US-ASCII` —
  lx-generated Java sources carry UTF-8 comments and the VM locale
  is C. Fix: `LANG=C.utf8 LC_ALL=C.utf8` +
  `JAVA_TOOL_OPTIONS=-Dfile.encoding=UTF-8` (already in
  `~/workspace/spike-tmp/lx-env.sh`).
- **API drift (1.13 → 1.14 AAR):** `PlatformInterface` gained
  shell/bridge/neighbor-monitor methods and lost
  `systemCertificates()`/`useProcFS()` (CA store is read natively
  now); `TunOptions.dnsServerAddress` became a StringIterator;
  `CommandServerHandler` gained `connectSSHAgent()` and
  `triggerNativeCrash()`. The app was adapted in v0.4.1 (see README).
- The shallow-clone version stamp caveat from §2 applies here too:
  the desktop binary reports `1.14.7-lx.1`; the authoritative version
  evidence is the tag/commit and the `v1.14.7-lx.47` Go module stamp
  inside the shipped `libbox.so`.

## VERDICT: GO — WITH WORKAROUNDS

The full core **was built on this VM, end to end**: the AmneziaWG fork
(sing-box-lx) compiled for Linux, its AWG sample configs validate, and a
**real Android `libbox.aar` (arm64-v8a, with `with_awg` in the build tags)
was produced by gomobile bind here** and saved to `core/spike/`:

| Artifact | Size | Notes |
|---|---|---|
| `core/spike/libbox.aar` | 32 MB | API-24 variant, arm64-only, **debug** build; inside: `jni/arm64-v8a/libbox.so` = 76.6 MB uncompressed (unstripped — a release bind uses `-s -w` and will be smaller) |
| `core/spike/libbox-legacy.aar` | 26 MB | API-21 legacy variant, arm64-only, debug |

Workarounds needed on this VM (all proven, see §6 recipe): proxy-only
egress, `TMPDIR` off the tiny `/tmp` tmpfs, `CGO_LDFLAGS_ALLOW='-l:.*'`,
and PATH fixes for `gobind`/`javac`. Not yet attempted: the production
multi-ABI (non-debug) bind — same flow, ~4× the work of the arm64 one;
no blocker is expected, but it is **untested**, so the verdict is
GO-WITH-WORKAROUNDS rather than plain GO. Runtime behaviour (tunnel,
UDP, handshake) cannot be tested here at all — see §7.

---

## 1. Toolchain on this VM (observed)

| Item | State |
|---|---|
| Go | **Not installed** on PATH (`go: command not found`). Downloaded `go1.27.4.linux-amd64.tar.gz` (68 MB) from go.dev through the proxy in ~20 s; `go version` → `go1.27.4 linux/amd64`. Works. |
| git / curl | Present (git 2.43.0). |
| Java | Not on PATH, but the portable toolchain JDK is **OpenJDK 17.0.21.1** (`~/workspace/toolchain/jdk/bin/java --version`) — exactly what sing-box's `build_libbox` demands (it hard-fails unless the version string contains `openjdk 17`). |
| Android SDK | `~/workspace/toolchain/sdk/` has platforms + build-tools + platform-tools, **but NO NDK and no cmake** (`ls sdk/ndk*` → no such file). |
| Android NDK | Downloaded `android-ndk-r28c-linux.zip` from dl.google.com — HTTP 200, Content-Length 722,261,334 (~689 MiB), extracted to 2.2 GB. **NDK r28 is the version sing-box-lx's docs require** for the AWG libbox build. |
| Network egress | Proxy-only. `HTTP(S)_PROXY`/`ALL_PROXY` env vars are set to the runtime egress proxy. Direct TCP without the proxy fails: `curl --noproxy '*' https://github.com` → code `000`, exit 35. Everything below went through the proxy. |
| UDP | **Blocked, confirmed directly**: Python `sendto` to 1.1.1.1:53 → `PermissionError: [Errno 1] Operation not permitted`. No WireGuard handshake or tunnel test is possible here. |
| `/tmp` | tmpfs, **512 MB total** — too small for Go build temp files (this bit us, §5). Disk on `/home` is fine (147 GB free). RAM ~8 GB, 4 vCPU (≈1.5 shared cores) — builds are slow but complete. |
| Go modules | `GOPROXY=https://proxy.golang.org,direct` works through the proxy: test `go get github.com/sagernet/sing@v0.8.6` succeeded in ~14 s, and both full builds below downloaded their entire module graphs this way. |

## 2. Source availability (observed)

All clones are shallow (`--depth 1`) and succeeded through the proxy:

| Repo | Result | Notes |
|---|---|---|
| `SagerNet/sing-box` | ✅ ~35 s | Default branch is `testing`, at tag `v1.15.0-alpha.16`; its `go.mod` requires `go 1.26.11`. **Use a stable branch/fork for production, not this alpha.** |
| `helloworld1479/sing-box-lx` | ✅ ~15 s | The AWG fork. `go.mod` requires `go 1.24.7`; version is derived from the nearest upstream stable tag (1.13.x series — the shallow clone has no tags, so our test binary stamped `-lx.1`; a full clone stamps properly, e.g. `1.13.13-lx.1`). |
| ↳ its submodule `submodules/wireguard-go` (`Leadaxe/wireguard-go-awg2-lx`, branch `lx`) | ✅ | `git submodule update --init --depth 1 submodules/wireguard-go` works; **required** — the AWG runtime lives there. Always clone with `--recurse-submodules`. |
| `SagerNet/sing-box-for-android` (SFA) | ✅ | Reference app; see §3. `clients/android` in the sing-box repo is just a submodule pointing here. |
| `zzeygarnik/sing-box-extended` (upstream: shtorm-7) | ✅ | Alternative AWG fork (AmneziaWG 1.5, `go 1.26.4`). Not built in this spike; lx was preferred because its `build_libbox` already bakes `with_awg` into the Android AAR (see §4). |

## 3. Android build path (from source, verified)

- Upstream `Makefile`: `lib_android` → `go run ./cmd/internal/build_libbox -target android`;
  `lib_install` → `go install github.com/sagernet/gomobile/cmd/gomobile@v0.1.13` + `gobind`.
  In this session gomobile/gobind v0.1.13 installed cleanly (~83 s) and were used for the successful bind.
- `build_libbox` (lx tree) runs `gomobile bind` on `./experimental/libbox` with
  `-javapkg=io.nekohasekai -libname=box`, producing two AARs:
  **main** (Android API 24 → `libbox.aar`) and **legacy** (API 21, no naive outbound → `libbox-legacy.aar`).
  Default target is all ABIs (`android`); the `-debug` flag narrows it to `android/arm64` — used for this spike.
  It requires OpenJDK 17 (checked in code) and finds the NDK via `$ANDROID_HOME/ndk/<ver>` or `$ANDROID_NDK_HOME`.
- **App-side integration pattern (from SFA source, cloned and read):**
  - Gradle consumes the AAR as a plain file dependency: `implementation(files("libs/libbox.aar"))`
    (SFA `app/build.gradle.kts` lines 187–190; play/other flavours use `libbox.aar`, the legacy flavour `libbox-legacy.aar`).
  - `Application.setupLibbox()` initialises the library once (SFA `Application.kt`).
  - A `VpnService` subclass (`sfa/bg/VPNService.kt`) + a `PlatformInterfaceWrapper`
    implement libbox's `PlatformInterface`: `openTun(options: TunOptions): Int` builds the
    Android TUN via `VpnService.Builder().establish()` and returns the fd; it also handles
    default-network monitoring, `protect()` for outbound sockets, DNS, etc.
  - A background `BoxService` wraps libbox's `CommandServer` and calls
    `startOrReloadService(configContent, options)` to start/stop the core with a sing-box JSON config.
  - Cyber6's Kotlin app will follow exactly this pattern (own package, our UI); the generated
    Java API surface confirmed during the bind includes `Libbox`, `CommandServer`, `CommandClient`,
    `PlatformInterface`, `TunOptions`, `SetupOptions` (package `io.nekohasekai.libbox`).
  - SFA targets minSdk 24 (main) / 21 (legacy) and ABIs `armeabi-v7a, arm64-v8a, x86, x86_64`.
    **Cyber6 should ship arm64-v8a first** (matches our minSdk 24 and every modern phone);
    adding ABIs later is just a non-debug bind + split APKs/AAB.
- Expected sizes (measured, debug arm64): AAR 32 MB → the APK will grow by roughly the
  compressed AAR size for one ABI. Release (stripped, all tags) not measured yet.

## 4. AmneziaWG in sing-box-lx (confirmed from its docs + source + a built binary)

- Build tag: **`with_awg`**. lx's `cmd/internal/build_libbox/main.go` (line 72) appends
  `with_xhttp, with_awg` to the shared tag set, so the stock `make lib_android` flow in the lx
  tree produces an AAR **with AWG already included** — no patching by us required.
  (Desktop tag set: `Makefile.lx` `LX_TAGS`, same `with_awg`.)
- Without the tag, an AWG field in a config is **rejected at load time with an explicit error**
  (no silent downgrade) — good for debugging.
- Fields live on a normal sing-box **`wireguard` endpoint** (alongside `private_key`, `peers`, …),
  mapped **1:1 from an `awg.conf`/`[Interface]` section** (lx docs, `docs/lx-config.md` §2):

  | `.conf` key | sing-box JSON | Type / meaning |
  |---|---|---|
  | `Jc` | `jc` | int — junk packets before handshake |
  | `Jmin` / `Jmax` | `jmin` / `jmax` | int — junk packet min/max size |
  | `S1` / `S2` | `s1` / `s2` | int — junk prepended to init / response handshake msgs |
  | `S3` / `S4` | `s3` / `s4` | int — junk prepended to cookie-reply / transport msgs (AWG 2.x) |
  | `H1`–`H4` | `h1`–`h4` | int (AWG 1.x) **or** `"min-max"` string (AWG 2.0 ranged headers, picked randomly per message) |
  | `I1`–`I5` | `i1`–`i5` | string — AWG 2.0 CPS decoy packets, tag format (`<b 0x…>`, `<c>`, `<t>`, `<r N>`, …) |
  | `[Peer] PublicKey/PresharedKey/Endpoint/AllowedIPs/PersistentKeepalive` | `peers[0]` fields | `Endpoint host:port` → `address` + `port` |

- **Parser note for Cyber6:** our current `.conf` parser extracts Jc/Jmin/Jmax/S1/S2/H1–H4 —
  extend it with **S3, S4 and I1–I5** so AWG 2.0 configs round-trip losslessly.
- **MTU gotcha (lx docs):** with `s3`/`s4` set, every transport packet grows; use **MTU 1280**
  for AWG endpoints (lx defaults an AWG endpoint without explicit MTU to 1280 instead of the
  plain-WG 1408). A too-high MTU lets the handshake succeed but silently breaks data.
- **Proven in this session:** the lx tree was built for Linux with the full LX tag set
  (`with_awg` included) — binary 34 MB, build ~5.2 min — and
  `./sing-box check -c lx-test/config/awg2_basic.json` and `awg2_ranged.json` both **passed**
  (the ranged file exercises the AWG 2.0 `"min-max"` header form and `i1`).

## 5. What failed on the way (all fixed; recorded so we don't rediscover them)

The gomobile bind failed 3 times before succeeding — each failure is a VM/env quirk, not a code problem:

1. `gomobile: gobind was not found` — `gobind` lives in `$GOPATH/bin`, which wasn't on `PATH`. Fix: add it.
2. `os/signal: write /tmp/go-build…/importcfg: no space left on device` — `/tmp` is a 512 MB tmpfs.
   Fix: `TMPDIR=<workspace dir>`.
3. `github.com/sagernet/cronet-go/lib/android_arm64: invalid flag in #cgo LDFLAGS: -l:libcronet.a` —
   newer Go rejects that flag by default. Fix: `CGO_LDFLAGS_ALLOW='-l:.*'`.
4. `javac: executable file not found in $PATH` — gomobile calls plain `javac`. Fix: `$JAVA_HOME/bin` on `PATH`.

After those, the identical command succeeded in ~2.3 min (warm caches): `BIND_EXIT=0`,
`libbox.aar` (32 MB) + `libbox-legacy.aar` (26 MB).

## 6. Concrete build recipe for the core (when we do it for real)

```bash
# 0. One-time tool setup (all through the proxy; ~25 min total, mostly downloads)
cd ~/workspace
curl -LO https://go.dev/dl/go1.27.4.linux-amd64.tar.gz   # or current stable
tar -xzf go*.tar.gz                                        # -> go/
curl -LO https://dl.google.com/android/repository/android-ndk-r28c-linux.zip
unzip android-ndk-r28c-linux.zip                           # -> android-ndk-r28c/

# 1. Source: FULL clone (tags needed for a proper version stamp)
git clone --recurse-submodules https://github.com/helloworld1479/sing-box-lx.git
cd sing-box-lx                                             # submodules/wireguard-go is mandatory

# 2. Environment (the four workarounds are the JAVA/PATH/TMPDIR/CGO lines)
export PATH=$PWD/../go/bin:$HOME/go/bin:$PATH              # adjust to actual Go location
export GOPATH=~/workspace/gopath GOMODCACHE=$GOPATH/pkg/mod GOCACHE=~/workspace/gocache
export TMPDIR=~/workspace/tmp                              # NOT /tmp (512 MB tmpfs)
export JAVA_HOME=~/workspace/toolchain/jdk                 # OpenJDK 17 — required
export PATH=$JAVA_HOME/bin:$GOPATH/bin:$PATH               # javac + gobind must be findable
export ANDROID_HOME=~/workspace/toolchain/sdk
export ANDROID_NDK_HOME=~/workspace/android-ndk-r28c       # NDK r28
export CGO_LDFLAGS_ALLOW='-l:.*'                           # cronet-go flag

# 3. gomobile (SagerNet fork)
go install github.com/sagernet/gomobile/cmd/gomobile@v0.1.13
go install github.com/sagernet/gomobile/cmd/gobind@v0.1.13

# 4a. Spike/debug AAR (arm64 only — what this spike proved):
go run ./cmd/internal/build_libbox -target android -debug  # -> libbox.aar + libbox-legacy.aar

# 4b. Production AAR (all ABIs, stripped — UNTESTED here, expect ~4x the arm64 time):
go run ./cmd/internal/build_libbox -target android         # or: make lib_install && make lib_android

# 5. Sanity checks before wiring into the app
./sing-box version   # after `make -f Makefile.lx lx-build` (desktop build, same tags)
./sing-box check -c lx-test/config/awg2_basic.json
```

App wiring after that: drop `libbox.aar` into the app as a file dependency (manual-build
equivalent of SFA's `implementation(files("libs/libbox.aar"))`), add a `VpnService` +
`PlatformInterface` implementation modelled on SFA's `bg/VPNService.kt` /
`bg/PlatformInterfaceWrapper.kt`, a `BoxService`-style wrapper around `CommandServer`,
and generate sing-box JSON from Cyber6 profiles (V2Ray links → outbounds; WG/AWG `.conf` →
`wireguard` endpoint per the §4 mapping, MTU 1280 when S3/S4 present).

## 7. Must be tested on the user's Android device (cannot be tested here)

1. **Any real tunnel at all** — UDP is blocked on this VM (EPERM on send), and there is no
   Android runtime here. First on-device test: import the user's existing VLESS profile,
   connect via VpnService, confirm traffic flows and the exit IP changes.
2. **WireGuard/WARP handshake** with a real `.conf` (the core's UDP dialer must not be
   blocked by the app's own TUN — the SFA pattern handles this via `protect()`/auto-route,
   but only a device proves it).
3. **AmneziaWG handshake + data** against a real AWG server, including the MTU-1280 behaviour
   (handshake OK + data flowing, not just handshake).
4. **The endpoint scanner's real handshake mode** (SPEC Mode A/B) — same UDP constraint.
5. **Performance/battery** of the debug AAR vs a release AAR, and behaviour on the user's
   specific device/Android version (foreground-service + VPN permission flow).

## Appendix — session evidence index

- Scratch area used: `~/workspace/spike-tmp/` (Go 1.27.4, NDK r28c, GOPATH/GOCACHE, build logs
  `lx-build.log`, `libbox-bind*.log`) and `/tmp/spike/` (clones: sing-box, sing-box-lx, sfa,
  sing-box-extended). These are scratch and may be deleted; the durable outputs are this file
  and `core/spike/*.aar`.
- Key timings: sing-box clone ~35 s · Go tarball ~20 s · gomobile install ~83 s ·
  lx desktop build (with_awg) ~5.2 min · successful arm64 AAR bind ~2.3 min (warm cache).
