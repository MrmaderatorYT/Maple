# Maple

A PC emulator for Android built on QEMU. Runs full x86-64 and ARM64 virtual machines on a
phone: Linux ISOs, Android-x86 / BlissOS, Windows installers (XP to 11, x86 and ARM), BSDs, DOS,
ReactOS, Haiku. No root, no accounts, no ads, no tracking, no paid tier — every feature is free.

Written in **Java only** (no Kotlin, no AndroidX — the APK has no Kotlin runtime in it) plus a
small C library and the QEMU binaries built with the NDK.

## Layout

| Path | What |
|---|---|
| `app/src/main/java/.../model` | `VmConfig` (one VM), `VmStore` (JSON on disk), `OsType` |
| `app/src/main/java/.../qemu` | `QemuCommandBuilder` (per-OS virtual hardware), `VmSession` (process, QMP, vCPU pinning, hot-plugged shared drive and USB devices), `Snapshots`, `SerialConsole`, `VmService` (foreground service, heat and battery guard), `QmpClient`, `NativeBridge` |
| `app/src/main/java/.../display` | `RfbClient` (VNC over a unix socket, with QEMU's scancode, relative-pointer and audio extensions), `VmDisplayView` (rendering, trackpad / direct touch / mouse, keyboard), `Viewport` (scaling, zoom and pan) |
| `app/src/main/java/.../iso` | `IsoInspector` — reads the ISO label, El Torito boot catalog and `/EFI/BOOT` to pick OS, architecture and firmware |
| `app/src/main/java/.../library` | OS library: catalog, resumable HTTPS download, checksum verification, unpacking |
| `app/src/main/java/.../console` | `TerminalEmulator` (VT100/xterm subset) and `TerminalView` for the guest's serial port |
| `app/src/main/java/.../util` | `Fat32Image` (writes and reads FAT32 disk images), `SharedFolder`, `VmArchive` (export/import), `UtmImporter` |
| `app/src/main/java/.../ui` | VM list, VM editor, OS library, VM screen, snapshots, serial console, log |
| `app/src/main/cpp` | `libmaple.so`: fork/exec with inherited file descriptors, thread affinity, framebuffer blit |
| `app/src/main/assets/os_catalog.json` | OS library entries (official URLs + SHA-256/512) |
| `native/qemu` | Script that cross-compiles QEMU for Android and installs it into the app |

## How it works

QEMU runs as a child process started from the app's native library directory (the binaries are
packaged as `lib*.so` so Android extracts them and allows them to be executed). The app talks to
it over two unix sockets: VNC for display, input and sound, and QMP for control (pause, network
cable, saved states, power button). Files picked with the system file chooser are handed to
QEMU as inherited file descriptors (`-add-fd` / `/dev/fdset`), so disk images are used in place
without copying.

**Shared folder.** The user picks a folder with the system folder picker; no broad storage
permission is used. Before the VM starts, the folder is written into a FAT32 image (built by
`Fat32Image`, not by QEMU's 504 MB `vvfat` driver) which is plugged into the guest as a USB
stick. After shutdown the image is read back and files the guest created or changed are copied
into the folder. The image is only rebuilt when the folder changed on the phone.

**Hot plug.** The shared drive and passed-through USB devices are attached over QMP while the VM
runs and detached again before a state is saved, so saved states only ever contain the hardware
from the command line and stay loadable.

**USB devices.** Android opens the device (`UsbManager`), the descriptor is sent to QEMU over the
QMP socket (`add-fd`), and `usb-host` wraps it with libusb. QEMU needs one small patch for this
(`native/qemu/patches/qemu/0003-usb-host-android-no-discovery.patch`).

The same round trip can be run from the VM menu while the VM is running ("Sync shared
folder"): the drive is unplugged, changes are copied, and it is plugged back in.

**Disc drive.** x86 VMs always have a CD drive, empty if no image is set. The disc is changed
or ejected at run time with QMP's tray commands; a picked image reaches QEMU as a file
descriptor, like USB devices.

**Zoom.** A two-finger pinch zooms into the guest screen (`Viewport`); zoomed in, the picture
follows the pointer, or is dragged with two fingers in direct-touch mode.

**Log.** The VM menu shows the QEMU command line, QEMU's output and the app's own recent log
lines, ready to share in a bug report.

**Snapshots** are QEMU internal snapshots in the VM's qcow2 disk, listed through QMP for a
running VM and with `qemu-img` for a stopped one.

**Export / import.** A `.maplevm` file is a gzip-compressed tar archive with the settings, the
disk image and the UEFI variable store; it opens with ordinary archive tools.

**Serial console.** The guest's first serial port is a unix socket; the app keeps it connected
for the VM's lifetime and renders it with its own terminal emulator.

**Networking** is user-mode (slirp). Forwarded ports listen on the phone only unless "reachable
from the local network" is turned on. A real bridge onto the Wi-Fi network needs root on Android
and is not offered.

## Build

```bash
native/qemu/build.sh
```

```bash
./gradlew assembleDebug
```

The first command builds QEMU and its firmware into `app/src/main/jniLibs/arm64-v8a` and
`app/src/main/assets/qemu` (see `native/qemu/README.md`). It is only needed once. The APK is
written to `app/build/outputs/apk/debug/app-debug.apk`. Requirements: JDK 17, Android SDK
platform 36, NDK 28.2, CMake 3.22.

Target: Android 10+ (API 29), arm64-v8a.

## Licensing

Maple itself is licensed under the GNU GPL version 3 (see `LICENSE`).

The bundled QEMU binaries are separate programs licensed under the GNU GPL version 2; they
statically include GLib, libusb (LGPL), pixman, libslirp and others. The exact upstream sources,
versions and patches are listed in `native/qemu/README.md`.
