# Development

## Architecture

```
ui/        Compose screens and RailyardViewModel (what is selected and shown)
service/   RailyardEngine (state of all kernels), TerminalSession, KernelService
bridge/    NativeBridge (JNI), SafBridge (shared folders), models
go/mobile/ C-shared library: JNI in jni_bridge_android.c, its Go side in bridge.go
go/internal/  The VM engine
```

- **Go engine (`go/`)** — Compiles via `c-shared` + standard Android JNI (`JNI_OnLoad`) into `app/src/main/jniLibs/<abi>/librailyard.so`. Calls answer with JSON. All of them run off the main thread, and the engine reports changes and console output through callbacks.
- **Console output** — Go collects it for 8 ms before it hands it over, so a guest that prints a lot costs a hundred JNI calls per second and not thousands. When a guest stops, `Console.reset` readies the terminal for the next boot.
- **Native terminal (`org.connectbot:termlib`)** — ConnectBot’s Compose + `libvterm` terminal emulator with scrollback, pinch-to-zoom, selection + magnifying glass, URL detection, and IME input. `TerminalModeTracker` and `TuiScroll` add swipe scrolling in full-screen programs.
- **Graphical programs (`DisplayScreen.kt`, `assets/display/`, `go/mobile/display.go`)** — The Display tab of a Debian kernel shows the windows of Wayland and X11 programs. See [Graphical programs](guide.md#graphical-programs).
- **Per-folder sharing via Android SAF (`SafBridge.kt` + `go/mobile/saf_fs.go`)** — Shared folders use `ACTION_OPEN_DOCUMENT_TREE` with persisted per-folder URI permissions instead of `MANAGE_EXTERNAL_STORAGE`. Metadata uses `DocumentsContract`, while file I/O detaches a real Linux file descriptor so Go’s `virtiofs` reads/writes at native speed.
- **Background execution (`KernelService`)** — Android foreground service (`specialUse`) that runs while a kernel does, or while Debian is downloaded or a kernel exported or imported. See [In the background](guide.md#in-the-background).

## Build

Requires `ANDROID_HOME` (SDK + NDK), Go 1.27+, and JDK 21 or newer:

```sh
# 1. Build Go native libraries (arm64-v8a and x86_64), again after each change in go/
./build-go.sh

# 2. Install on a connected device
./gradlew installRelease   # optimized: judge the speed of the UI by this one
./gradlew installDebug     # for development, 2-3 times slower
```

Go optimizes the engine for what `go/mobile/default.pgo` says is hot ([PGO](https://go.dev/doc/pgo)). `./profile-go.sh` makes that file anew, from what all kinds of programs do in Debian kernels: run it after an update of roomette or Go. It needs QEMU's user mode, for the architecture that your computer is not.

The release build is signed with the debug key. To publish it, set a key of your own in `app/build.gradle.kts`.

## Test

```sh
./gradlew testDebugUnitTest
cd go && go vet ./... && go test ./...
```

`RAILYARD_DEBIAN=1 go test ./internal/vm` also boots Debian, and runs a Wayland and an X11 program.

The tests in `app/src/androidTest` need Android: they go through JNI, Android's folder dialog, WebView and the UI, each with a real kernel. They run in an app of their own, `dev.blazskufca.railyard.e2e`, as they delete every kernel in it:

```sh
ABIS=x86_64 ./build-go.sh                # for an emulator, after each change in go/
./gradlew connectedE2eAndroidTest        # on what is connected, a phone or an emulator
```

`.github/workflows/tests.yml` runs all of this for every push, and starts a kernel in the release build. Started by hand, it also runs the tests of the app on Android 10, and with 16 KB pages.
