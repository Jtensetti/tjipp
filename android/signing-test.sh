#!/bin/sh
set -eu

unsigned=${1:?Usage: signing-test.sh release-unsigned.apk}
test -f "$unsigned"

apksigner=${APKSIGNER:-$(find "$ANDROID_HOME/build-tools" -type f -name apksigner -print | sort -V | tail -n 1)}
keytool=${KEYTOOL:-$JAVA_HOME/bin/keytool}
test -x "$apksigner"
test -x "$keytool"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT HUP INT TERM
password=synthetic-only

create_key() {
    store=$1
    alias=$2
    common_name=$3
    "$keytool" -genkeypair -noprompt -storetype PKCS12 \
        -keystore "$store" -storepass "$password" -keypass "$password" \
        -alias "$alias" -keyalg RSA -keysize 3072 -sigalg SHA256withRSA \
        -validity 2 -dname "CN=$common_name,O=Example test,C=SE" >/dev/null 2>&1
}

sign() {
    store=$1
    alias=$2
    output=$3
    "$apksigner" sign --ks "$store" --ks-key-alias "$alias" \
        --ks-pass "pass:$password" --key-pass "pass:$password" \
        --out "$output" "$unsigned"
    "$apksigner" verify --verbose --print-certs "$output" >/dev/null
}

certificate_digest() {
    report=$("$apksigner" verify --print-certs "$1" 2>&1)
    digest=$(printf '%s\n' "$report" \
        | sed -En 's/^.*Signer[^:]*:?[[:space:]]+certificate SHA-256 digest:[[:space:]]*([0-9a-fA-F]{64})[[:space:]]*$/\1/p' \
        | sort -u)
    if test "${#digest}" -ne 64; then
        printf '%s\n' "$report" >&2
        return 1
    fi
    printf '%s\n' "$digest"
}

verify_pin() {
    expected=$1
    apk=$2
    actual=$(certificate_digest "$apk")
    test -n "$actual" && test "$actual" = "$expected"
}

create_key "$work/trusted.p12" trusted 'Tjipp synthetic trusted signer'
sign "$work/trusted.p12" trusted "$work/first.apk"
sign "$work/trusted.p12" trusted "$work/second.apk"

sha256sum "$work/first.apk" "$work/second.apk"
cmp "$work/first.apk" "$work/second.apk"
trusted_digest=$(certificate_digest "$work/first.apk")
test -n "$trusted_digest"
verify_pin "$trusted_digest" "$work/second.apk"

create_key "$work/untrusted.p12" untrusted 'Tjipp synthetic untrusted signer'
sign "$work/untrusted.p12" untrusted "$work/untrusted.apk"
if verify_pin "$trusted_digest" "$work/untrusted.apk"; then
    echo 'Certificate pin accepted an untrusted signer.' >&2
    exit 1
fi

echo "Synthetic signed APKs are byte-identical; trusted certificate SHA-256: $trusted_digest"
echo 'An APK signed by the untrusted synthetic key was rejected.'
