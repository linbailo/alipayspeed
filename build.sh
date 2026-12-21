#!/bin/bash
set -euo pipefail
BT=/root/workspace/android-build-tools/android-14
SYSBT=/usr/lib/android-sdk/build-tools/debian
SDK=/tmp/android-34/android.jar
SRC=app/src/main
OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"
"$SYSBT/aapt2" compile --dir "$SRC/res" -o "$OUT/res.zip"
"$SYSBT/aapt2" link -o "$OUT/base.apk" -I "$SDK" \
  --manifest "$SRC/AndroidManifest.xml" \
  --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 20 --version-name 2.0 \
  -A "$SRC/assets" \
  "$OUT/res.zip"
find "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
find app/src/main/java -name '*.java' >> "$OUT/sources.txt"
javac -source 8 -target 8 -Xlint:-options \
  -classpath "$SDK:app/libs/api-82.jar" \
  -d "$OUT/classes" @"$OUT/sources.txt"
jar cf "$OUT/classes.jar" -C "$OUT/classes" .
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$SDK" --output "$OUT/dex" "$OUT/classes.jar"
cp qj_classes.dex "$OUT/dex/classes2.dex"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
cd "$OUT"
zip -q -j unsigned.apk dex/classes.dex
zip -q -j unsigned.apk dex/classes2.dex
cd ..
"$SYSBT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
KS=${TOKCLAIM_KS:-signing/tokclaim-release.jks}
KS_ALIAS=${TOKCLAIM_KS_ALIAS:-tokclaim}
if [ -z "${TOKCLAIM_KS_PASS:-}" ] && [ -f signing/keystore.pass ]; then
  TOKCLAIM_KS_PASS=$(cat signing/keystore.pass)
fi
if [ -z "${TOKCLAIM_KS_PASS:-}" ]; then
  echo "缺少签名密码：设置 TOKCLAIM_KS_PASS，或把密码放到 signing/keystore.pass"
  exit 1
fi
if [ ! -f "$KS" ]; then
  echo "找不到签名 keystore：$KS"
  exit 1
fi
"$SYSBT/apksigner" sign --ks "$KS" --ks-pass "pass:$TOKCLAIM_KS_PASS" \
  --ks-key-alias "$KS_ALIAS" --key-pass "pass:$TOKCLAIM_KS_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT/TokClaimLSP-2.0.apk" "$OUT/aligned.apk"
"$SYSBT/apksigner" verify --print-certs "$OUT/TokClaimLSP-2.0.apk" | head -5
ls -lh "$OUT/TokClaimLSP-2.0.apk"
