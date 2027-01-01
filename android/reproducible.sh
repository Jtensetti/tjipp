#!/bin/sh
set -eu

gradle=${1:-gradle}
project=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT HUP INT TERM

copy_project() {
    destination=$1
    mkdir -p "$destination"
    tar -C "$project" --exclude='./.gradle' --exclude='./build' --exclude='./.local' -cf - . \
        | tar -C "$destination" -xf -
}

build() {
    label=$1
    zone=$2
    output=$3
    destination="$work/$label"
    copy_project "$destination"
    TZ=$zone GRADLE_USER_HOME="$work/gradle-home" "$gradle" \
        --no-daemon --no-build-cache --no-configuration-cache \
        -p "$destination" assembleRelease
    find "$destination/build/outputs/apk/release" -type f -name '*.apk' \
        -print -quit > "$output"
    test -s "$output"
}

build first UTC "$work/first.path"
build second Pacific/Honolulu "$work/second.path"
first=$(cat "$work/first.path")
second=$(cat "$work/second.path")

sha256sum "$first" "$second"
cmp "$first" "$second"
echo 'Release APKs are byte-identical across clean source trees and time zones.'
