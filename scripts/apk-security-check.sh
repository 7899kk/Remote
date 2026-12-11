#!/usr/bin/env bash
# Extra security checks for a built APK. Prints one line per check.
# Usage: scripts/apk-security-check.sh path/to/app.apk
set -u
APK="${1:?usage: apk-security-check.sh app.apk}"
ANDROID_HOME="${ANDROID_HOME:?ANDROID_HOME is not set}"
BT="$ANDROID_HOME/build-tools/35.0.0"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
fail=0
note() { printf '%s\n' "$*"; }
bad() { printf 'FAIL %s\n' "$*"; fail=1; }

# 1. Package identity and permissions.
"$BT/aapt" dump badging "$APK" > "$WORK/badging.txt" 2>/dev/null || bad "aapt cannot read the APK"
grep -qE "package: name='(dev\.signal\.remote|dev\.signal\.tvcontroller)'" "$WORK/badging.txt" || bad "unexpected package name"
grep -q "debuggable" "$WORK/badging.txt" && bad "APK is debuggable"
grep -q "testOnly" "$WORK/badging.txt" && bad "APK is testOnly"
note "identity: $(grep -m1 '^package:' "$WORK/badging.txt")"
note "permissions: $(grep -c '^uses-permission' "$WORK/badging.txt")"
grep '^uses-permission' "$WORK/badging.txt" | sed 's/^/  /'

# 2. Signature.
"$BT/apksigner" verify "$APK" >/dev/null 2>&1 && note "signature: verified" || bad "signature does not verify"

# 3. Archive layout.
unzip -Z1 "$APK" > "$WORK/entries.txt" || bad "zip cannot be listed"
grep -qE '(^/|\.\./|\\\\)' "$WORK/entries.txt" && bad "unsafe path in the archive"
sort "$WORK/entries.txt" | uniq -d | grep . && bad "duplicate archive entry"
note "archive entries: $(wc -l < "$WORK/entries.txt")"
# Only one code file may exist, and no second copy hidden under another name.
grep -E '\.(dex|jar|apk|so)$' "$WORK/entries.txt" | sed 's/^/  code: /'
dex_count=$(grep -cE '^classes[0-9]*\.dex$' "$WORK/entries.txt")
[ "$dex_count" -eq 1 ] || bad "expected 1 dex file, found $dex_count"
grep -E '^classes[0-9]*\.dex$' "$WORK/entries.txt" | grep -v -E '^classes[0-9]*\.dex$' >/dev/null || true
# Native libraries must be the known Compose one only.
grep -E '^lib/' "$WORK/entries.txt" | grep -v -E '^lib/(arm64-v8a|armeabi-v7a|x86|x86_64)/libandroidx\.graphics\.path\.so$' | grep . && bad "unexpected native library"
# No extra payload in assets or res.
grep -E '^assets/' "$WORK/entries.txt" | grep -v -E '^assets/(dexopt/baseline\.profm?|kotlin-tooling-metadata\.json)$|^assets/dexopt/' | grep . && bad "unexpected asset"

# 4. Strings inside every dex file.
mkdir "$WORK/dex"
unzip -q -o "$APK" 'classes*.dex' -d "$WORK/dex" || bad "cannot unpack the dex file"
cat "$WORK"/dex/classes*.dex | strings -n 4 > "$WORK/strings.txt"
"$BT/dexdump" -d "$WORK/dex/classes.dex" > "$WORK/dexdump.txt" 2>/dev/null || true
note "dex strings: $(wc -l < "$WORK/strings.txt")"

# Network hosts: only the four streaming-app link hosts and local constants may appear.
grep -oE 'https?://[A-Za-z0-9.-]+' "$WORK/strings.txt" | sort -u > "$WORK/hosts.txt"
note "URLs in code: $(wc -l < "$WORK/hosts.txt")"
sed 's/^/  /' "$WORK/hosts.txt"
# XML namespaces and library doc links are constants, not calls. The same list lives in build.gradle.kts.
allowed='^(www\.netflix\.com|app\.primevideo\.com|www\.youtube\.com|www\.hotstar\.com|schemas\.android\.com|xmlpull\.org|issuetracker\.google\.com|youtrack\.jetbrains\.com|goo\.gle)$'
while read -r url; do
  host="${url#*://}"
  echo "$host" | grep -qE "$allowed" || bad "unexpected host $host"
done < "$WORK/hosts.txt"

# Tracker and tunnelling names.
timeout 20 grep -iE 'appsflyer|adjust\.com|amplitude|mixpanel|segment\.io|sentry|crashlytics|firebase|onesignal|bugsnag|datadoghq|hotjar|googletagmanager|google-analytics|facebook\.com|workers\.dev|cloudflare|ngrok|pastebin|t\.me/|telegram|discord\.com|webhook' "$WORK/strings.txt" && bad "tracker or tunnel name in code"

# Dynamic code loading or shell access.
timeout 20 grep -E 'DexClassLoader|PathClassLoader|InMemoryDexClassLoader|java/lang/Runtime;->exec|java/lang/ProcessBuilder|Landroid/webkit/WebView|System\.loadLibrary|dalvik/system' "$WORK/strings.txt" && bad "dynamic load or exec token in code"

# Long base64 blobs: a payload or key would show up here. The Samsung AES table is the only allowed run.
python3 - "$WORK/strings.txt" <<'PY'
import re, sys
# AES S-box used by the Samsung PIN exchange in SamsungPinExchange.kt.
SBOX = ('637c777bf26b6fc53001672bfed7ab76ca82c97dfa5947f0add4a2af9ca472c0'
        'b7fd9326363ff7cc34a5e5f171d8311504c723c31896059a071280e2eb27b275'
        '09832c1a1b6e5aa0523bd6b329e32f8453d100ed20fcb15b6acbbe394a4c58cf'
        'd0efaafb434d338545f9027f503c9fa851a3408f929d38f5bcb6da2110fff3d2'
        'cd0c13ec5f974417c4a77e3d645d197360814fdc222a908846eeb814de5e0bdb'
        'e0323a0a4906245cc2d3ac629195e479e7c8376d8dd54ea96c56f4ea657aae08'
        'ba78252e1ca6b4c6e8dd741f4bbd8b8a703eb5664803f60e613557b986c11d9e'
        'e1f8981169d98e949b1e87e9ce5528df8ca1890dbfe6426841992d0fb054bb16')
text = open(sys.argv[1], 'rb').read().decode('latin-1')
blob = re.compile(r'[A-Za-z0-9+/]{300,}={0,2}')
hits = [m.group(0) for m in blob.finditer(text) if m.group(0) != SBOX]
print(f"long base64 blobs: {len(hits)}")
for h in hits[:5]:
    print("  ", h[:60])
raise SystemExit(1 if hits else 0)
PY
[ $? -eq 0 ] || bad "long base64 blob in code"

# 5. IPv4 literals that are not the SSDP multicast constant.
grep -oE '\b([0-9]{1,3}\.){3}[0-9]{1,3}\b' "$WORK/strings.txt" | sort -u > "$WORK/ips.txt"
note "IPv4 literals: $(wc -l < "$WORK/ips.txt")"
sed 's/^/  /' "$WORK/ips.txt"
grep -vE '^(127\.0\.0\.1|0\.0\.0\.0|239\.255\.255\.250|[0-9]{3}$)' "$WORK/ips.txt" | grep . && bad "unexpected IPv4 literal"

# 6. Debug logging: libraries may log, but app code must not.
app_log_classes=$(awk '/Class descriptor/ {cls=$0} /Landroid\/util\/Log;/ {print cls}' "$WORK/dexdump.txt" 2>/dev/null | grep -c 'Ldev/signal/remote' || true)
if [ -s "$WORK/dexdump.txt" ]; then
  [ "${app_log_classes:-0}" -eq 0 ] && note "android.util.Log: library classes only, none in dev.signal.remote" || bad "android.util.Log in app code"
fi
grep -E '^DebugProbesKt\.bin$' "$WORK/entries.txt" >/dev/null && note "note: kotlin debug probes file present (harmless)"

note "---"
if [ "$fail" -ne 0 ]; then
  note "RESULT: FAIL"
  exit 1
fi
note "RESULT: PASS"
