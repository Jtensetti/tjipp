#!/usr/bin/env bash
set -euo pipefail

apk="${1:-}"
test -f "$apk" || { echo "Usage: $0 release.apk" >&2; exit 64; }

aapt="${AAPT:-}"
if test -z "$aapt"; then
  aapt=$(find "${ANDROID_HOME:?ANDROID_HOME is required}/build-tools" -type f -name aapt -print | sort -V | tail -1)
fi
test -x "$aapt" || { echo "Android aapt was not found." >&2; exit 69; }

apkanalyzer="${APKANALYZER:-${ANDROID_HOME}/cmdline-tools/latest/bin/apkanalyzer}"
test -x "$apkanalyzer" || { echo "Android apkanalyzer was not found." >&2; exit 69; }

badging=$("$aapt" dump badging "$apk")
manifest=$("$apkanalyzer" manifest print "$apk")

expect_line() {
  local expected="$1"
  grep -Fqx "$expected" <<<"$badging" || {
    echo "Release metadata mismatch: expected $expected" >&2
    exit 1
  }
}

grep -q "^package: name='se\.folkidentitet\.tjipp\.preview' versionCode='1' versionName='0\.1\.0'" <<<"$badging" || {
  echo "Unexpected application id or version." >&2
  exit 1
}
expect_line "sdkVersion:'28'"
expect_line "targetSdkVersion:'35'"

if grep -q "^application-debuggable" <<<"$badging"; then
  echo "Release APK is debuggable." >&2
  exit 1
fi
if grep -Eq "uses-permission[^:]*: name='android\.permission\.(INTERNET|ACCESS_NETWORK_STATE)'" <<<"$badging"; then
  echo "Release APK unexpectedly has network permission." >&2
  exit 1
fi
grep -Eq 'android:usesCleartextTraffic="false"' <<<"$manifest" || {
  echo "Cleartext traffic is not explicitly disabled." >&2
  exit 1
}

packages=$("$apkanalyzer" dex packages --defined-only "$apk")
if grep -Eq '(^|[[:space:]])com\.google\.(android\.gms|firebase)([[:space:].]|$)' <<<"$packages"; then
  echo "Release APK embeds Google Play Services or Firebase classes." >&2
  exit 1
fi

echo "Release audit passed: preview package, API 28–35, non-debuggable, offline and free of Play Services/Firebase classes."
