<div align="center">

<img src="docs/icon.svg" width="96" alt="">

# Railyard Mobile

Real Linux kernels in an Android app. No root needed.

[![Tests](https://github.com/blazskufca/railyard-mobile/actions/workflows/tests.yml/badge.svg)](https://github.com/blazskufca/railyard-mobile/actions/workflows/tests.yml)
![Android 10+](https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack_Compose-7F52FF?logo=kotlin&logoColor=white)
![Go](https://img.shields.io/badge/Go-engine-00ADD8?logo=go&logoColor=white)

</div>

> [!WARNING]
> **This is experimental.** Expect bugs, and keep a copy of what matters to you elsewhere.
>
> **Do not treat it as a sandbox.** The JIT/engine in [roomette](https://github.com/adrianliechti/roomette) that runs the kernels is young and big, and it runs inside the app itself. A program that breaks out of Linux can do what the app can, such as read your shared folders and your other kernels. Run only what you trust.

<div align="center">

<img src="https://github.com/user-attachments/assets/e285acff-7078-4ce7-99c4-0b8dcee51812" width="30%" alt="Creating a Debian kernel"> <img src="https://github.com/user-attachments/assets/29ba214a-4eb3-4abf-b0f1-fb29a0e5323c" width="30%" alt="The console of a Debian kernel"> <img src="https://github.com/user-attachments/assets/28f116a3-284f-4db3-ace1-1b39cc25041b" width="30%" alt="An X11 calculator on the Display tab">

</div>

## Features

- **BusyBox or Debian**: a small shell that starts at once, or Debian 13 with `apt`
- **A proper terminal**: scrollback, selection, pinch to zoom, and the keys that a phone's keyboard lacks
- **Graphical programs**: Wayland and X11 windows on the Display tab
- **Shared folders**: only the ones that you pick, without access to all files
- **Ports**: open Linux's on the phone, or to other devices in the network
- **Links and notifications**: `xdg-open` and `notify` in Linux reach the phone
- **Export and import**: a whole kernel as one `.tar.zst` file

The [guide](docs/guide.md) explains how each of them works.

## Build

You need the Android SDK and NDK (`ANDROID_HOME`), Go 1.27+ and JDK 21+:

```sh
./build-go.sh              # the engine, again after each change in go/
./gradlew installRelease   # on the connected device
```

## Test

```sh
./gradlew testDebugUnitTest
cd go && go test ./...
```

GitHub also boots Debian and runs the app on an emulator, for every push. [Development](docs/development.md) has the details, and the architecture.

## Built with

[roomette](https://github.com/adrianliechti/roomette) runs the kernels, [wland](https://github.com/pithings/wland) and [xwayland-satellite](https://github.com/Supreeeme/xwayland-satellite) show their windows, [termlib](https://github.com/connectbot/termlib) is the terminal, and [Sora Editor](https://github.com/Rosemoe/sora-editor) edits the scripts.

## License

Railyard's own code is under the [MIT License](LICENSE). What it includes from other projects keeps its license:

- The Linux kernel and BusyBox, which come with roomette: [GPL-2.0](https://github.com/adrianliechti/roomette#license)
- wland: [MIT and MPL-2.0](app/src/main/assets/display/wland/LICENSE)
- xwayland-satellite: [MPL-2.0](go/internal/guest/wland/LICENSE.xwayland-satellite)
- termlib: [Apache-2.0](https://github.com/connectbot/termlib/blob/main/LICENSE)
- Sora Editor: [LGPL-2.1](https://github.com/Rosemoe/sora-editor/blob/main/LICENSE), with [Atom's grammar for shell](app/src/main/assets/shellscript/LICENSE) (MIT)
