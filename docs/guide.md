# Guide

## Graphical programs

In the console of a Debian kernel:

```sh
apt-get update
apt-get install -y foot && wland foot &                          # Wayland
apt-get install -y xwayland x11-apps && wland xcalc &            # X11
```

`wland PROGRAM` starts the program and has the app show the Display tab. Every user of the guest can do that and has windows of their own: the tab shows those of the user who started a program last. The parts are from [wland](https://github.com/pithings/wland) (MIT and MPL-2.0) and [xwayland-satellite](https://github.com/Supreeeme/xwayland-satellite) (MPL-2.0):

```
program → wlandr (Wayland server in the guest) → AF_VSOCK → Go → JNI → WebView (wland's viewer)
```

- The relay `wlandr` keeps the windows, so programs go on while the tab is closed, and the page gets them again when it comes back.
- Nothing listens on the network, and the page can load only the app's assets.
- There is no GPU. Programs draw in software, and only what changed goes to the screen.
- X11 programs get a finger as touch, which most take as a click. One that watches the mouse only, such as `xeyes`, does not follow it.
- `./update-wland.sh` fetches another version of both. The relay and the viewer must be of the same release.

## Console user

The console of a Debian kernel is root's, without a password. To have it ask for the password of somebody else, with BusyBox init or systemd, add the user, stop the kernel and set Settings → **Console user**:

```sh
apt-get install -y sudo && useradd -m -s /bin/bash -G sudo ada && passwd ada
```

If Linux has no such user, or one without a password, the console is root's and says so. This is not a lock: who has the phone can empty the setting.

## Scripts

What the app itself runs in Linux are the scripts in `go/internal/guest/scripts`, such as the agent, which tells the app that the kernel is up, or the command `wland`. Settings → **Scripts** shows them. While the kernel is stopped they can be changed there, for this kernel alone and from its next start on. The editor says what stops working if a script is broken.

Only changed scripts are saved, in `vm.json`, and go along with a clone or an export. They stay as they are when the app is updated, and all others change with it. At every start the app puts the scripts into Linux's memory and not on the disk, so **Reset** repairs even a kernel that does not start any more.

Only a file that you write or delete in Debian itself, such as `/usr/local/bin/wland`, is on the disk. It wins over the app's, and Reset does not help. To get the app's back, delete the one below `/data/distros/debian/upper` as root, and restart the kernel.

The editor is [Sora Editor](https://github.com/Rosemoe/sora-editor) (LGPL-2.1), and its colors come from [Atom's grammar for shell](https://github.com/atom/language-shellscript) (MIT).

## Links and notifications

In the console of either guest:

```sh
xdg-open https://example.com     # opens the phone's browser
make; notify "build done"        # shows a notification on the phone
```

`xdg-open` takes `http`, `https` and `mailto` links. Android lets no app open a browser from the background, so then a notification has the link, to tap.

Any program in Linux can use both commands, so they cannot flood the phone: one that comes within 3 seconds of another fails, and a kernel has at most one notification with a link and one with a text, the newest.

## Ports

Settings → **Published ports** opens ports of Linux on the phone's `127.0.0.1`: `8080:80` is Linux's port 80 as 8080. With `lan:` before it, as in `lan:8022:22`, a port is open to other devices too, in every network that the phone joins. Android lets no app open ports below 1024.

**Share localhost with this phone** needs no list of ports: a program that listens in Linux is on the phone's `localhost` at the same port, and the other way round. Every app on the phone then reaches all of Linux's ports, also those that are for Linux only, so it is off until you turn it on. Of two kernels that use the same port, the first has it.

## In the background

Kernels go on while another app is open. Once the screen is off, Android lets the phone sleep, and they pause until it wakes. **Run while the screen is off**, below the list of kernels, keeps the phone awake while a kernel runs, which takes more battery. Downloads, exports and imports do that by themselves, and a download that was cut off goes on from where it was.

When Android ends the app, running kernels are gone as if somebody had pulled the plug. The app says so at its next start, with the reason if Android has one (from Android 11 on), and offers to start them again.

## Storage

A kernel's disk takes only the space that Linux has written to, so it can be larger than what the phone has left. Linux cannot know, and its file system breaks off when a write fails. So with less than 384 MiB free, running kernels are shut down cleanly, and with less than 512 MiB none is started, created, cloned or imported. The app warns below 1 GiB.

A kernel whose settings cannot be read is listed as damaged and can only be deleted. One whose settings are merely not valid can be corrected in Settings.

## Export and import

Settings → **Export** writes a stopped kernel to one `.tar.zst` file, and **Import** in the list of kernels makes a kernel of it, on this device or another. Published ports, a shared localhost and shared folders are not in the file. A Debian kernel's disk has what changed since the Debian image, which every device downloads by itself. `vm.json` has the checksum of that image, as the disk is of no use on another one.

An import is refused if the file is damaged or incomplete, or if the superblock of its disk is damaged or does not fit the disk. The rest of the file system is not checked: `e2fsck -fy data.ext4` on a computer does that, and repairs it.

On a computer, to get at the files:

```sh
tar --zstd -xf desk.tar.zst              # vm.json and data.ext4, in its full size
sudo mount -o loop,ro data.ext4 /mnt
```
