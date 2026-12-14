#!/bin/sh
# Standalone launcher. This also supplies the body of install.sh via tools/embed.main.kts.
set -eu
mode=run
version=${GRADLE_TO_KTC_VERSION:-0.1.0}
tag=v${version#v}
root=${GRADLE_TO_KTC_DOWNLOAD_ROOT:-https://github.com/Heapy/gradle-to-ktc/releases/download}
pin=${GRADLE_TO_KTC_SHA256:-}

fail() {
    printf 'gradle-to-ktc: %s\n' "$*" >&2
    exit 1
}
sha256() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum | awk '{print $1}'
    else
        shasum -a 256 | awk '{print $1}'
    fi
}
fetch() {
    curl -q -fsSL --retry 3 --proto '=https,file' --proto-redir '=https' -o "$2" "${root%/}/$tag/$1"
}
check_pin() {
    case "$pin" in *[!0-9a-f]*|'') fail "Invalid SHA-256 for $asset" ;; esac
    [ "${#pin}" = 64 ] || fail "Invalid SHA-256 for $asset"
}
case "$root" in
    https://*|file:///*) ;;
    *) fail "Use an HTTPS release URL or local file:/// mirror" ;;
esac
printf '%s\n' "$tag" | grep -Eq '^v[0-9]+\.[0-9]+\.[0-9]+$' || fail "Invalid release version"
case "$tag" in *[!0-9v.]*) fail "Invalid release version" ;; esac
case "$(uname -s)-$(uname -m)" in
    Darwin-arm64) platform=macos-arm64 ;;
    Linux-x86_64) platform=linux-x64 ;;
    Linux-aarch64|Linux-arm64) platform=linux-arm64 ;;
    *) fail "No native release for $(uname -s)/$(uname -m). Use the JVM JAR on JDK 17+." ;;
esac

asset=gradle-to-ktc-$platform.tar.gz
if [ -n "$pin" ]; then check_pin; fi
origin=$(printf '%s\n%s' "${root%/}" "$pin" | sha256)
[ "${#origin}" = 64 ] || fail "A SHA-256 utility is required"
cache=${XDG_CACHE_HOME:-$HOME/.cache}/gradle-to-ktc/$tag/$platform/$origin
binary=$cache/gradle-to-ktc
original_mask=$(umask)
umask 077
mkdir -p "$cache"
if [ ! -x "$binary" ] || [ ! -f "$cache/binary.sha256" ] ||
   [ "$(sha256 <"$binary")" != "$(cat "$cache/binary.sha256")" ] ||
   [ ! -f "$cache/archive.sha256" ] ||
   { [ -n "$pin" ] && [ "$pin" != "$(cat "$cache/archive.sha256")" ]; }; then
    work=$(mktemp -d "$cache/.fetch.XXXXXXXX")
    trap 'rm -rf "$work"' EXIT
    trap 'exit 1' INT TERM HUP
    if [ -z "$pin" ]; then
        fetch "$asset.sha256" "$work/checksum"
        pin=$(awk -v file="$asset" 'NR == 1 && NF == 2 && $2 == file { value=$1 } END { if (NR == 1) print value }' "$work/checksum")
    fi
    check_pin
    fetch "$asset" "$work/archive"
    [ "$(sha256 <"$work/archive")" = "$pin" ] || fail "Checksum mismatch for $asset"
    tar -xOzf "$work/archive" gradle-to-ktc >"$work/cli"
    [ -s "$work/cli" ] || fail "Missing executable in $asset"
    chmod 755 "$work/cli"
    sha256 <"$work/cli" >"$work/binary.sha256"
    printf '%s\n' "$pin" >"$work/archive.sha256"
    mv -f "$work/cli" "$binary"
    mv -f "$work/binary.sha256" "$cache/binary.sha256"
    mv -f "$work/archive.sha256" "$cache/archive.sha256"
    rm -rf "$work"
    trap - EXIT INT TERM HUP
fi

if [ "$mode" = install ]; then
    [ "$#" = 0 ] || fail "Use GRADLE_TO_KTC_INSTALL_DIR to choose a destination"
    dest=${GRADLE_TO_KTC_INSTALL_DIR:-$HOME/.local/bin}
    mkdir -p "$dest"
    [ ! -d "$dest/gradle-to-ktc" ] || fail "The destination is a directory"
    staging=$(mktemp "$dest/.gradle-to-ktc.XXXXXXXX")
    trap 'rm -f "$staging"' EXIT
    cp "$binary" "$staging"
    chmod 755 "$staging"
    mv -f "$staging" "$dest/gradle-to-ktc"
    printf 'Installed %s in %s/gradle-to-ktc\n' "$tag" "$dest"
    exit 0
fi
umask "$original_mask"
exec "$binary" "$@"
