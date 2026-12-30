#!/usr/bin/env bash
# Runs all kinds of programs in Debian kernels (TestWorkload), and writes where
# the engine spends its time to go/mobile/default.pgo. Go's compiler finds that
# file by its name, and optimizes what is hot: https://go.dev/doc/pgo
#
# The profile is of both architectures, as each has a translator of its own. The
# one that this computer is not runs in QEMU's user mode (qemu-aarch64 or
# qemu-x86_64).
#
# The file is in the repository. Run this after an update of roomette or Go. An
# old profile does no harm, but helps less with code that has changed. It takes
# about 20 minutes, and downloads Debian and packages.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$ROOT_DIR/build"
TMP="$(mktemp -d -p "$ROOT_DIR/build")"
trap 'rm -rf "$TMP"' EXIT
export TMPDIR="$TMP" # as /tmp may be in memory, and the kernels take some GB
export GOTMPDIR=/tmp # which the profile names
cd "$ROOT_DIR/go"

profile() { # GOARCH ROUNDS TESTS [EMULATOR]
    # Without the paths of this computer, and without the last profile, for the
    # new one not to depend on it.
    CGO_ENABLED=0 GOARCH="$1" RAILYARD_DEBIAN=1 RAILYARD_WORKLOAD="$2" \
        go test -count=1 -timeout 2h -trimpath -pgo=off ${4:+-exec "$4"} -o "$TMP/$1.test" \
        -run "^($3)\$" -v -cpuprofile "$TMP/$1.prof" ./internal/vm | sed "s/^/$1: /"
}

# Emulation is too slow for the time limits of the other tests, and gives more
# samples in fewer rounds.
all='TestWorkload|TestDebianSystemd|TestDebianDisplay'
case "$(go env GOHOSTARCH)" in
    amd64) here=amd64 there=arm64 emulator=qemu-aarch64 ;;
    arm64) here=arm64 there=amd64 emulator=qemu-x86_64 ;;
    *)     echo "Unsupported architecture" >&2; exit 1 ;;
esac
profile "$there" 2 TestWorkload "$emulator" &
profile "$here" 4 "$all"
wait $!

go tool pprof -proto "$TMP/$here.prof" "$TMP/$there.prof" > "$TMP/default.pgo" 2> /dev/null
mv "$TMP/default.pgo" mobile/default.pgo
ls -lh mobile/default.pgo
