#!/usr/bin/env bash
set -euo pipefail
umask 077
export LC_ALL=C
root="$(cd "$(dirname "$0")/.." && pwd)"
: "${MEATLIGHT_KEYSTORE:?请提供仓库外的 PKCS12 签名文件}"
: "${MEATLIGHT_KEYSTORE_PASSWORD:?请从安全存储加载密码}"
export MEATLIGHT_KEYSTORE_PASSWORD
[[ $# == 2 && "$1" != "$2" ]] || { echo '用法：scripts/sign-apk.sh 输入未签名APK 输出APK' >&2; exit 2; }
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
BT="${BUILD_TOOLS:-$(find "$SDK/build-tools" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -1)}"
expected="$(tr -d '\r\n:' < "$root/signing/certificate.sha256" | tr A-F a-f)"
[[ "$expected" =~ ^[0-9a-f]{64}$ ]] || { echo '无效固定指纹' >&2; exit 1; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
"$BT/zipalign" -f 4 "$1" "$tmp/aligned.apk"
"$BT/apksigner" sign --ks "$MEATLIGHT_KEYSTORE" --ks-type PKCS12 --ks-key-alias meatlight \
  --ks-pass env:MEATLIGHT_KEYSTORE_PASSWORD --key-pass env:MEATLIGHT_KEYSTORE_PASSWORD \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$tmp/signed.apk" "$tmp/aligned.apk"
"$BT/apksigner" verify --verbose --print-certs "$tmp/signed.apk" > "$tmp/certs.txt"
actual="$(sed -n 's/^Signer #1 certificate SHA-256 digest: //p' "$tmp/certs.txt" | tr -d '\r\n:' | tr A-F a-f)"
[[ "$actual" == "$expected" ]] || { echo '证书指纹错误：拒绝生成发布 APK' >&2; exit 1; }
mkdir -p "$(dirname "$2")"
cp "$tmp/signed.apk" "$2"
echo '固定签名验证通过'
