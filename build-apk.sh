#!/usr/bin/env bash
# 无需 Gradle 或联网，使用已安装的 Android SDK 进行本地构建。
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
BT="${BUILD_TOOLS:-$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1)}"
PLAT="${ANDROID_PLATFORM:-$(find "$SDK/platforms" -mindepth 1 -maxdepth 1 -type d -name 'android-[0-9]*' 2>/dev/null | sort -V | tail -1)}"
JAR="$PLAT/android.jar"
for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$JAR"; do [ -e "$f" ] || { echo "缺少 Android SDK 文件：$f"; exit 1; }; done
rm -rf build/classes build/dex build/generated build/compiled-res.zip
mkdir -p build/classes build/dex build/generated
sed 's/<manifest /<manifest package="com.local.meatlight" /' app/src/main/AndroidManifest.xml > build/AndroidManifest.xml
"$BT/aapt2" compile --dir app/src/main/res -o build/compiled-res.zip
"$BT/aapt2" link --java build/generated -R build/compiled-res.zip -o build/base.apk -I "$JAR" --manifest build/AndroidManifest.xml --min-sdk-version 23 --target-sdk-version 34 --version-code 6 --version-name 0.3.1 -A app/src/main/assets
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$JAR" -d build/classes $(find app/src/main/java build/generated -name '*.java')
"$BT/d8" --min-api 23 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes*.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
if [[ -n "${MEATLIGHT_KEYSTORE:-}" || -n "${MEATLIGHT_KEYSTORE_PASSWORD:-}" ]]; then
  bash scripts/sign-apk.sh build/aligned.apk build/MeatLight-v0.3.1.apk
else
  if [ ! -f build/debug.keystore ]; then keytool -genkeypair -keystore build/debug.keystore -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Local Development,C=US'; fi
  "$BT/apksigner" sign --ks build/debug.keystore --ks-key-alias androiddebugkey --ks-pass pass:android --key-pass pass:android --out build/MeatLight-v0.3.1-debug.apk build/aligned.apk
  "$BT/apksigner" verify --verbose build/MeatLight-v0.3.1-debug.apk
  echo '仅本地调试签名，不可用于正式发布'
fi
