#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME="$HOME/workspace/jdk17"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$HOME/workspace/android-sdk"
BT="$SDK/build-tools/35.0.0"
ANDROID_JAR="$SDK/platforms/android-35/android.jar"
OUT="$ROOT/android/build"
VERSION_NAME="7.394.0"
APK_OUT="$HOME/workspace/your_files/marvel-ai-v${VERSION_NAME}.apk"

echo "== kb.json 生成 =="
cd "$ROOT"
python3 - <<'PY'
import json
from app import kb
records, errors = kb.load_records()
print("records", len(records), "errors", errors)
assert not errors, f"KB load errors: {errors}"
issues = kb.validate(records)
assert not issues, f"KB validation issues: {issues[:10]}"
records = [r for r in records if r["kind"] != "document"]
slim = [{k: r[k] for k in ("id","universe","kind","title","body","classification","source")} for r in records]
import re
ids = [r["id"] for r in slim]
assert len(ids) == len(set(ids)), "duplicate ids"
for r in slim:
    assert r["title"] and r["title"] != r["id"], f"raw id title: {r['id']}"
    assert r["body"].strip(), f"empty body: {r['id']}"
    assert r["source"].strip(), f"empty source: {r['id']}"
    assert r["universe"] in kb.UNIVERSES, f"bad universe: {r['id']}"
    assert r["classification"] in kb.CLASSES, f"bad classification: {r['id']}"
    assert not re.search(r"\b(mcu|def|fox)-[a-z]+-[a-z0-9-]+\b", r["title"] + "\n" + r["body"]), f"raw id leak: {r['id']}"
    assert not re.search(r"(sk-[A-Za-z0-9_-]{20,}|AIza[A-Za-z0-9_-]{20,}|gsk_[A-Za-z0-9]{20,})", r["body"]), "key-like string in KB"
print("kb check ok:", len(slim), "records")
with open("android/assets/kb.json","w",encoding="utf-8") as f:
    json.dump(slim, f, ensure_ascii=False)
PY

rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/res"
echo "== aapt2 compile/link =="
"$BT/aapt2" compile --dir "$ROOT/android/res" -o "$OUT/res.zip"
"$BT/aapt2" link -o "$OUT/app-unsigned.apk" -I "$ANDROID_JAR" \
  --manifest "$ROOT/android/AndroidManifest.xml" \
  "$OUT/res.zip" \
  --min-sdk-version 26 --target-sdk-version 35 \
  --version-code 999 --version-name "$VERSION_NAME" \
  -A "$ROOT/android/assets"

echo "== javac =="
javac -encoding UTF-8 -source 17 -target 17 -Xlint:deprecation -cp "$ANDROID_JAR" -d "$OUT/classes" \
  "$ROOT/android/src/jp/muse/marvelai/MainActivity.java"

echo "== d8 =="
mapfile -t CLASS_FILES < <(find "$OUT/classes" -name '*.class' -print)
"$BT/d8" --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" "${CLASS_FILES[@]}"

cd "$OUT"
cp app-unsigned.apk app-with-dex.apk
zip -q app-with-dex.apk -j dex/classes.dex
"$BT/zipalign" -f -p 4 app-with-dex.apk app-aligned.apk

echo "== 署名 =="
KS="$ROOT/android/debug.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias androiddebugkey -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass android -keypass android -dname "CN=Marvel AI,O=Muse,C=JP"
fi
mkdir -p "$HOME/workspace/your_files"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android --out "$APK_OUT" app-aligned.apk
"$BT/apksigner" verify "$APK_OUT"
"$BT/aapt2" dump badging "$APK_OUT" | head -3
unzip -l "$APK_OUT" | grep -E "classes.dex|kb.json"
ls -la "$APK_OUT"
echo "BUILD OK: $APK_OUT"
