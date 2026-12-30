#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)}"
if [[ -z "${NDK:-}" || ! -d "$NDK" ]]; then
    echo "Android NDK not found under $SDK/ndk. Set ANDROID_HOME or ANDROID_NDK_HOME." >&2
    exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
case "$HOST_OS" in
    linux)  HOST_TAG="linux-x86_64" ;;
    darwin) HOST_TAG="darwin-x86_64" ;;
    *)      echo "Unsupported host OS: $HOST_OS" >&2; exit 1 ;;
esac

TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin"
API_LEVEL="${ANDROID_API_LEVEL:-29}"
OUT_BASE="$ROOT_DIR/app/src/main/jniLibs"

ABIS="${ABIS:-arm64-v8a x86_64}"

build_abi() {
    local abi="$1"
    local goarch cc
    case "$abi" in
        arm64-v8a)
            goarch="arm64"
            cc="$TOOLCHAIN/aarch64-linux-android${API_LEVEL}-clang"
            ;;
        x86_64)
            goarch="amd64"
            cc="$TOOLCHAIN/x86_64-linux-android${API_LEVEL}-clang"
            ;;
        *)
            echo "Unsupported ABI: $abi" >&2
            exit 1
            ;;
    esac

    if [[ ! -x "$cc" ]]; then
        echo "NDK clang not found: $cc" >&2
        exit 1
    fi

    local out_dir="$OUT_BASE/$abi"
    mkdir -p "$out_dir"
    echo "Building librailyard.so for $abi (GOARCH=$goarch, API=$API_LEVEL)..."
    (
        cd "$ROOT_DIR/go"
        CGO_ENABLED=1 \
        GOOS=android \
        GOARCH="$goarch" \
        CC="$cc" \
        CGO_LDFLAGS="-Wl,-z,max-page-size=16384" \
        go build -buildmode=c-shared -ldflags="-s -w" -o "$out_dir/librailyard.so" ./mobile
    )
    rm -f "$out_dir/librailyard.h"
    ls -lh "$out_dir/librailyard.so"
}

for abi in $ABIS; do
    build_abi "$abi"
done
