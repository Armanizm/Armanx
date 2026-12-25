#!/bin/bash
# ساخت APK اشکال‌زدایی و کپی آن در Download/Armanx/APKs (آرمانکس آن را در «APKهای ساخته‌شده» نشان می‌دهد).
set -e
cd "$(dirname "$0")"
[ -f /etc/profile.d/armanx-android.sh ] && . /etc/profile.d/armanx-android.sh
if [ -z "$ANDROID_HOME" ] || [ ! -d "$ANDROID_HOME/platforms" ] || ! command -v java >/dev/null 2>&1; then
  echo "❌ ابزار ساخت APK نصب نیست. در آرمانکس: ابزارها › ابزار ساخت APK › نصب"
  exit 1
fi
[ -f local.properties ] || echo "sdk.dir=$ANDROID_HOME" > local.properties
echo "» ساخت APK (بار اول ۵ تا ۱۵ دقیقه طول می‌کشد؛ دفعه‌های بعد ۱ تا ۳ دقیقه)…"
./gradlew assembleDebug --console=plain
APK=app/build/outputs/apk/debug/app-debug.apk
if [ -d /root/armanx ]; then DEST=/root/armanx/APKs; else DEST=/root/projects/apk-out; fi
mkdir -p "$DEST"
cp -f "$APK" "$DEST/{{PROJECT}}-debug.apk"
echo "✅ APK ساخته شد: $DEST/{{PROJECT}}-debug.apk"
echo "برای نصب: آرمانکس › ابزارها › APKهای ساخته‌شده › نصب"
