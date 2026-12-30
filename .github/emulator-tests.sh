#!/usr/bin/env bash
# Runs on an emulator what only Android can tell: the tests in app/src/androidTest,
# and whether a kernel starts in the release build, whose names R8 has changed.
#
#   .github/emulator-tests.sh DIRECTORY    with app-e2e.apk, app-e2e-androidTest.apk
#                                          and app-release.apk, or folders with them
#
# What went wrong is in emulator-report/ then.
set -euo pipefail

APKS="$1"
REPORT=emulator-report
APP=dev.blazskufca.railyard
mkdir -p "$REPORT"

if [[ "$(adb get-serialno)" != emulator-* ]]; then
    echo "This is not an emulator. On a phone the release build could have somebody's kernels." >&2
    exit 1
fi

# Of the system's own apps, which a slow computer brings up, and which cover the app.
adb shell settings put global hide_error_dialogs 1

install() { # NAME
    adb install -r -t "$(find "$APKS" -name "$1" -print -quit)"
}

on_exit() {
    adb logcat -d > "$REPORT/logcat.txt" || true
    adb exec-out screencap -p > "$REPORT/screen.png" || true
}
trap on_exit EXIT

echo "::group::Tests in the app"
install app-e2e.apk
install app-e2e-androidTest.apk
# It exits with 0 whatever the tests do.
adb shell am instrument -w "$APP.e2e.test/androidx.test.runner.AndroidJUnitRunner" | tee "$REPORT/tests.txt"
grep -Eq '^OK \([1-9][0-9]* tests?\)' "$REPORT/tests.txt"
echo "::endgroup::"

# The middle of what has the text on the screen, as "X Y".
find_text() { # TEXT
    adb exec-out uiautomator dump /dev/tty 2> /dev/null | tr '>' '\n' | grep -F "text=\"$1" | head -n 1 |
        sed -nE 's/.* bounds="\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]".*/\1 \2 \3 \4/p' |
        awk '{ print int(($1 + $3) / 2), int(($2 + $4) / 2) }'
}

await_text() { # TEXT
    local position
    for _ in $(seq 30); do
        position="$(find_text "$1")" || true
        if [[ -n "$position" ]]; then
            echo "$position"
            return
        fi
        sleep 1
    done
    echo "There is no \"$1\" on the screen" >&2
    return 1
}

tap() { # TEXT
    local position
    position="$(await_text "$1")"
    # shellcheck disable=SC2086 # two words
    adb shell input tap $position
}

echo "::group::A kernel in the release build"
install app-release.apk
adb shell am start -W -n "$APP/.MainActivity"
tap "New kernel"
tap "Name"
adb shell input text smoke
tap "Create &amp; start"
await_text "Running"
adb shell pidof "$APP"
adb uninstall "$APP"
echo "::endgroup::"
