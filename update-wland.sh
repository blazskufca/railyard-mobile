#!/usr/bin/env bash
# Fetches wland (https://github.com/pithings/wland), which shows the windows of
# the guest's graphical programs: its relay for the guest, and its viewer for the
# app's Display tab. They speak one protocol, so both come from one release.
#
# With them comes xwayland-satellite (https://github.com/Supreeeme/xwayland-satellite),
# which shows the windows of X11 programs as Wayland's. Neither its project nor
# Debian has a binary, so it is Fedora's, which runs on the guest's Debian.
#
# The files are in the repository. Run this only to change the version, with the
# checksums that the release names.
set -euo pipefail

VERSION="v0.1.0-261208-e72f4c9"
RELAY_SHA256="87fea9c5ad35a13b0e35c71b90e5fd31f9f844e2257e4348316d22f6b238f0ab"
VIEWER_SHA256="14125b134a8772a858565dcd8dd5de5b531c2e53a570cc6c2bff9a00c0ebe0cb"

SATELLITE_VERSION="0.8.3"
SATELLITE_URL="https://kojipkgs.fedoraproject.org/packages/xwayland-satellite/$SATELLITE_VERSION/1.fc43/aarch64/xwayland-satellite-$SATELLITE_VERSION-1.fc43.aarch64.rpm"
SATELLITE_SHA256="0ddf1e8d5071d54d3edc407a5d9f855a784625c46b6ba7a74f8062f8ac7cf0ea"

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
RELAY_DIR="$ROOT_DIR/go/internal/guest/wland"
VIEWER_DIR="$ROOT_DIR/app/src/main/assets/display/wland"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

fetch() { # URL SHA256 FILE
    curl -fsSL -o "$TMP/$3" "$1"
    echo "$2  $TMP/$3" | sha256sum -c --quiet
}

RELEASE_URL="https://github.com/pithings/wland/releases/download/$VERSION"

# The guest is arm64 on every phone. This is the full build: the smaller one
# lacks the session profile, with which programs outlive the viewer.
fetch "$RELEASE_URL/wlandr-linux-arm64.tar.gz" "$RELAY_SHA256" relay.tar.gz
fetch "$RELEASE_URL/wland.tgz" "$VIEWER_SHA256" viewer.tar.gz
fetch "$SATELLITE_URL" "$SATELLITE_SHA256" satellite.rpm
mkdir -p "$TMP/viewer" "$RELAY_DIR" "$VIEWER_DIR"
tar -xzf "$TMP/relay.tar.gz" -C "$RELAY_DIR" wlandr
tar -xzf "$TMP/viewer.tar.gz" -C "$TMP/viewer" --strip-components=1
bsdtar -xf "$TMP/satellite.rpm" -C "$RELAY_DIR" --strip-components=3 ./usr/bin/xwayland-satellite
mkdir -p "$TMP/satellite"
bsdtar -xf "$TMP/satellite.rpm" -C "$TMP/satellite"
cat "$TMP/satellite/usr/share/licenses/xwayland-satellite/"{LICENSE,LICENSE.dependencies,cargo-vendor.txt} > "$RELAY_DIR/LICENSE.xwayland-satellite"

rm -f "$VIEWER_DIR"/*
cp "$TMP/viewer/LICENSE" "$RELAY_DIR/"
cp "$TMP/viewer/LICENSE" "$TMP/viewer/dist/wland.wasm" "$VIEWER_DIR/"
for module in client engine input view wm present dnd clipboard keymap keysyms-data link-ws link-stream remote-core; do
    cp "$TMP/viewer/dist/$module.mjs" "$VIEWER_DIR/"
done
echo "wland $VERSION, xwayland-satellite $SATELLITE_VERSION"
