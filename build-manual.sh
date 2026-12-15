## Offline manual build of Cyber6-v1.8.0.apk — no Gradle, no network.
# Offline manual build of Cyber6 v1.8.0 — no Gradle, no network.
# Mirrors the proven Spoty6 approach (see ~/workspace/spoti6-app/build-manual.sh):
# the VM blocks direct TCP from Java, so Gradle cannot fetch the AGP.
#
# The sing-box-lx core: core/spike/libbox.aar (arm64-v8a, with_awg +
# SPEC 032 VLESS encryption, built from Leadaxe/sing-box-lx tag
# v1.14.7-lx.47 — see core/FEASIBILITY.md addendum)
# is compiled against (classes.jar) and its jni/arm64-v8a/libbox.so is
# packaged into the APK under lib/arm64-v8a/. The APK is therefore big
# (~35 MB: the debug .so is ~77 MB unstripped, deflated on packaging;
# android:extractNativeLibs="true" is set in the manifest).
#
# v1.0 SECOND ENGINE: XTLS/libXray v26.11.9 (release AAR, see
# core/XRAY.md) — its classes.jar is compiled/dexed alongside (with
# the go/* gomobile support classes stripped: libbox's AAR ships
# signature-identical copies and d8 rejects duplicates) and its
# jni/arm64-v8a/libgojni.so is packaged next to libbox.so. The two
# cores NEVER share a process at runtime (Xray services run in the
# :xray process) — one Go runtime per process, per libXray's docs.
#
# v1.1 THIRD ENGINE: MASQUE (vendored usque, MIT — see
# core/MASQUE.md) — core/masque/libmasque.aar, gomobile-bound from
# the vendored tree; its .so is renamed libmasque.so (the stock
# libgojni.so name would collide with Xray's in the APK) and its
# classes.jar gets the same go/* strip as libXray's. MASQUE
# services run in the :masque process.
#
# v1.3.0 FOURTH native piece: the tun2socks layer for the Xray
# leg — hev-socks5-tunnel (MIT, vendored under
# core/tun2socks/hev; see core/XRAY.md §11), a plain C library
# (no second Go runtime in the :xray process). Its prebuilt
# arm64 .so is produced by core/tun2socks/build-android.sh and
# packaged from core/tun2socks/prebuilt/ WHEN PRESENT. When it
# is absent the build still succeeds (compile proof) but the
# APK is NOT device-shippable: the Xray service reports the
# missing tun2socks layer honestly at connect time. The build
# prints a loud warning in that case.
set -e
cd "$(dirname "$0")"

TOOLCHAIN="$HOME/workspace/toolchain"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
# The toolchain's kotlinc launcher defaults to -Xmx256M, which the
# full app module outgrew at v0.9.2 (IR-linking OOM) — give the
# compiler a real heap unless the caller already set one.
export JAVA_OPTS="${JAVA_OPTS:--Xmx2048m}"
SDK="${ANDROID_HOME:-$TOOLCHAIN/sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
KOTLINC="$TOOLCHAIN/kotlin/bin/kotlinc"
STDLIB="$TOOLCHAIN/kotlin/lib/kotlin-stdlib.jar"
if [ "${RELEASE:-0}" = "1" ]; then
  KEYSTORE="release/cyber6-release.keystore"
  KS_PASS="$(cat release/keystore-password.txt)"
  KS_ALIAS="cyber6"
else
  KEYSTORE="$TOOLCHAIN/debug.keystore"
  KS_PASS="android"
  KS_ALIAS="androiddebugkey"
fi

VERSION_CODE=163
VERSION_NAME=3.1.1
ABIS="${ABIS:-arm64-v8a}"
case "$ABIS" in
  "arm64-v8a") APK_NAME="Cyber6-v${VERSION_NAME}-arm64-v8a.apk" ;;
  "armeabi-v7a") APK_NAME="Cyber6-v${VERSION_NAME}-armeabi-v7a.apk" ;;
  *) APK_NAME="Cyber6-v${VERSION_NAME}-universal.apk" ;;
esac
# v1.3.0: tun2socks for the Xray leg (hev-socks5-tunnel, C).
HEV_SO="core/tun2socks/prebuilt/arm64-v8a/libhev-socks5-tunnel.so"
AAR="core/spike/libbox.aar"
XRAY_AAR="core/xray/libxray-android/libXray.aar"
MASQUE_AAR="core/masque/libmasque.aar"
# v0.8: ZXing core (QR import) — the ONLY added library (~594 KB jar).
ZXING_JAR="app/libs/zxing-core-3.5.3.jar"

OUT=build-manual
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/aar"

echo "==> extract libbox AAR"
unzip -o -q "$AAR" -d "$OUT/aar"
for abi in $ABIS; do
  mkdir -p "$OUT/native/lib/$abi"
  if [ "$abi" = "arm64-v8a" ]; then cp "$OUT/aar/jni/$abi/libbox.so" "$OUT/native/lib/$abi/libbox.so";
  else cp "core/spike/$abi/libbox.so" "$OUT/native/lib/$abi/libbox.so"; fi
done
LIBBOX_JAR="$OUT/aar/classes.jar"

echo "==> extract libXray AAR (v1.0 second engine)"
mkdir -p "$OUT/xray-aar"
unzip -o -q "$XRAY_AAR" -d "$OUT/xray-aar"
for abi in $ABIS; do cp "$OUT/xray-aar/jni/$abi/libgojni.so" "$OUT/native/lib/$abi/libgojni.so"; done
XRAY_JAR="$OUT/libxray-classes.jar"
cp "$OUT/xray-aar/classes.jar" "$XRAY_JAR"
# Strip the go/* gomobile support classes from the libXray jar:
# libbox's classes.jar already provides signature-identical copies
# (verified with javap — see core/XRAY.md) and d8 fails on
# duplicate type definitions. Each process loads only its own
# core's .so, whose JNI registration binds the shared classes.
zip -q -d "$XRAY_JAR" 'go/*' || true

echo "==> extract libmasque AAR (v1.1 third engine)"
mkdir -p "$OUT/masque-aar"
unzip -o -q "$MASQUE_AAR" -d "$OUT/masque-aar"
for abi in $ABIS; do
  if [ "$abi" = "arm64-v8a" ]; then cp "$OUT/masque-aar/jni/$abi/libmasque.so" "$OUT/native/lib/$abi/libmasque.so";
  else cp "core/masque/$abi/libmasque.so" "$OUT/native/lib/$abi/libmasque.so"; fi
done
MASQUE_JAR="$OUT/libmasque-classes.jar"
cp "$OUT/masque-aar/classes.jar" "$MASQUE_JAR"
# Same go/* strip as libXray (the shared go.Seq in the dex is
# libbox's; each engine process rebinds it — core/MASQUE.md §5).
zip -q -d "$MASQUE_JAR" 'go/*' || true

# v3.1.0: strip debug info from the Go cores in RELEASE
# builds (libbox/libmasque shipped unstripped: ~26 MB of
# debug data in the arm64 APK). Build output only — the
# source AARs/.so files are never modified, and no
# capability is removed (dynamic symbols stay).
if [ "${RELEASE:-0}" = "1" ]; then
  LLVM_STRIP="${LLVM_STRIP:-$TOOLCHAIN/ndk-dl/android-ndk-r27c/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip}"
  if [ -x "$LLVM_STRIP" ]; then
    for abi in $ABIS; do
      for lib in libbox.so libmasque.so; do
        f="$OUT/native/lib/$abi/$lib"
        before=$(stat -c%s "$f")
        "$LLVM_STRIP" --strip-debug --strip-unneeded "$f"
        echo "    strip $abi/$lib: $before -> $(stat -c%s "$f") bytes"
      done
    done
  else
    echo "    WARNING: llvm-strip not found at $LLVM_STRIP — cores unstripped"
  fi
fi

echo "==> aapt2 compile + link (generates R.java)"
sed 's|<manifest xmlns:android="http://schemas.android.com/apk/res/android">|<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.cyber6.client">|' \
    app/src/main/AndroidManifest.xml > "$OUT/AndroidManifest.xml"
"$BT/aapt2" compile --dir app/src/main/res -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$OUT/AndroidManifest.xml" \
    --java "$OUT/gen" \
    --min-sdk-version 24 --target-sdk-version 35 \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    "$OUT/res.zip"

echo "==> kotlinc"
"$KOTLINC" -classpath "$ANDROID_JAR:$LIBBOX_JAR:$ZXING_JAR:$XRAY_JAR:$MASQUE_JAR" \
    -jvm-target 17 -no-reflect \
    -d "$OUT/classes.jar" \
    $(find app/src/main/java -name '*.kt') \
    $(find "$OUT/gen" -name '*.java')

echo "==> d8 (dex: app + kotlin stdlib + libbox classes + zxing + libxray + libmasque)"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 24 \
    --output "$OUT/dex" "$OUT/classes.jar" "$STDLIB" "$LIBBOX_JAR" "$ZXING_JAR" "$XRAY_JAR" "$MASQUE_JAR"

echo "==> package dex + native libs into APK"
cp "$OUT/app-unsigned.apk" "$OUT/app.apk"
(cd "$OUT/dex" && zip -q -X "../app.apk" classes.dex)
NATIVE_LIBS=""
for abi in $ABIS; do NATIVE_LIBS="$NATIVE_LIBS lib/$abi/libbox.so lib/$abi/libgojni.so lib/$abi/libmasque.so"; done
# v1.3.0: the tun2socks .so joins the APK when its prebuilt
# exists (see the header note). Absent = compile-proof build
# only; the Xray service reports the missing layer at connect.
HEV_OK=1
for abi in $ABIS; do [ -f "core/tun2socks/prebuilt/$abi/libhev-socks5-tunnel.so" ] || HEV_OK=0; done
if [ "$HEV_OK" = "1" ]; then
    for abi in $ABIS; do
      cp "core/tun2socks/prebuilt/$abi/libhev-socks5-tunnel.so" "$OUT/native/lib/$abi/libhev-socks5-tunnel.so"
      NATIVE_LIBS="$NATIVE_LIBS lib/$abi/libhev-socks5-tunnel.so"
    done
    echo "    tun2socks: packaging for $ABIS"
else
    echo "    !!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!"
    echo "    WARNING: $HEV_SO NOT FOUND — this APK has NO"
    echo "    tun2socks layer and the Xray engine CANNOT carry"
    echo "    traffic on a device. Build it first with"
    echo "    core/tun2socks/build-android.sh. Compile proof only."
    echo "    !!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!"
fi
(cd "$OUT/native" && zip -q -X "../app.apk" $NATIVE_LIBS)

echo "==> zipalign + sign (debug key)"
[ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
# Fresh-install hardening (arm64-only APK failed first install
# on some phones while universal/update worked; the arm64 libs
# are byte-identical in both, so no content cause was found):
# 16 KB page alignment for stored entries/native libs and
# explicit v1+v2+v3 signing for maximum OEM installer compat.
"$BT/zipalign" -f -p 16384 "$OUT/app.apk" "$OUT/app-aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KS_ALIAS" \
    --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
    --min-sdk-version 24 \
    --v1-signing-enabled true --v2-signing-enabled true \
    --v3-signing-enabled true \
    --out "$OUT/$APK_NAME" "$OUT/app-aligned.apk"
"$BT/apksigner" verify -v "$OUT/$APK_NAME"
"$BT/zipalign" -c -p 16384 "$OUT/$APK_NAME"

cp -f "$OUT/$APK_NAME" "./$APK_NAME"
echo "Built: $(pwd)/$APK_NAME"
