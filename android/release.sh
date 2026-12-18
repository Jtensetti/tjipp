#!/bin/sh
# Sign a CI-built unsigned release locally. The signing key never leaves this computer.
# Usage: release.sh tjipp-unsigned.apk keystore.p12 alias EXPECTED_CERT_SHA256
set -eu
unsigned=${1:?unsigned APK}; store=${2:?keystore}; alias=${3:?alias}; expected=${4:?certificate SHA-256}
apksigner=${APKSIGNER:-$(find "${ANDROID_HOME:?ANDROID_HOME is required}/build-tools" -type f -name apksigner -print | sort -V | tail -n 1)}
aapt=${AAPT:-$(find "$ANDROID_HOME/build-tools" -type f -name aapt -print | sort -V | tail -1)}
version=$("$aapt" dump badging "$unsigned" \
  | sed -n "s/^package: name='se.folkidentitet.tjipp' versionCode='[0-9]*' versionName='\([0-9.]*\)'.*/\1/p")
test -n "$version" || { echo "Not a Tjipp release APK." >&2; exit 1; }
out="tjipp-$version.apk"
"$apksigner" sign --ks "$store" --ks-key-alias "$alias" --v1-signing-enabled false --v2-signing-enabled true \
  --v3-signing-enabled true --out "$out" "$unsigned"
actual=$("$apksigner" verify --print-certs "$out" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
test "$(printf %s "$actual" | tr A-F a-f)" = "$(printf %s "$expected" | tr A-F a-f)" || {
  rm -f "$out"; echo "Wrong signing key: $actual" >&2; exit 1; }
sha256sum "$out"
echo "Signed $out with $actual."
echo "Upload: gh release upload android-v$version $out --repo Jtensetti/tjipp"
