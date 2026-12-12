# DiPlay — Proton X50 Pre-FL - USB BLUETOOTH DONGLE REQUIRED

A customized port of **DiPlay** (derived from `MarioZero99/DiPlay-Geely-E01` and `DiPlay-Legacy-Android`) adapted for the **Malaysian Proton X50** infotainment head unit (**ECARX E01 / ATLAS OS**, MediaTek **MT6735**, **Android 5.1 / API 22**, `armeabi-v7a`).

A cheap dongle is required if you want Wireless Carplay.
**UGREEN CM591 Bluetooth 5.3 Dongle**
![CM951 Dongle](docs/screenshots/dongle.jpg)

Not Apple-certified, and not affiliated with Geely or ECARX. CarPlay is a trademark of Apple Inc.

This apk was initially started as a side project for me. I have now finished developing it, and do not wish to further improve anything on it. If any issue do arise when you are testing, do feel free to create an issue, but note that I will not be updating anything unless critical. (Currently a Year 3 Electronics Undergraduate, hope you understand!)

## Screens

The cockpit is laid out for the 1920×720 panel: a Slim Dock on the left, the connection stage in the middle, wireless/audio quick cards on the right. Settings live in a half-screen drawer; four driving-time controls live in the three-finger bar.

| Day · Dawn white | Night |
|---|---|
| ![Cockpit, day](docs/screenshots/ui-cockpit-day.png) | ![Cockpit, night](docs/screenshots/ui-cockpit-night.png) |

| Settings drawer | Cluster map and diagnostics |
|---|---|
| ![Settings drawer](docs/screenshots/ui-settings-drawer.png) | ![Cluster map and diagnostics](docs/screenshots/ui-drawer-display-cluster.png) |

**Exit confirmation**

![Exit confirmation](docs/screenshots/ui-exit-sheet.png)

> Screenshots come from the AVD development build. It carries no accessory identity, so the stage shows “CarPlay authentication could not be loaded”; the release package includes the identity and normally does not show that line. The settings screenshot predates the skin rename, so its buttons still show the old names; the app uses Dawn white / Sky blue / Night.

## Key Developments & Proton X50 Adaptations

### 1. Userspace USB Bluetooth Dongle Support (Wireless CarPlay)
Proton X50 ATLAS OS disables Android's native `BluetoothAdapter` (`com.android.bluetooth`) and binds internal Bluetooth hardware to `/system/bin/gocsdk`, which lacks 128-bit iAP2 UUID support in stock `AT#SP` commands. To enable wireless CarPlay without modifying `/system` firmware:
* **Pure-Kotlin Userspace HCI/RFCOMM Stack (`com.shilapi.xcertplay.usbbt`):** Ported the userspace Bluetooth stack from `DiPlay-Legacy-Android` (`v0.4.11`) over Android's `UsbManager` API, bypassing `/system/bin/gocsdk` completely without requiring kernel `btusb.ko` drivers.
* **Supported Dongles & Auto-Permission:** Added `UsbBtDeviceAttachedActivity` and `res/xml/usb_device_filter.xml` for plug-and-play detection of supported USB Bluetooth adapters, including **UGREEN CM591** (`0x10d7:0xb012` / Actions Semiconductor `0x2b89`) and **CSR8510** (`0x0a12:0x0001`).
* **Transport & MAC Resolution:** Wired `HybridBluetoothAdapter` (`UsbAdapterRoute`) and `BluetoothAddressResolver` so iAP2 RFCOMM negotiation and local Bluetooth MAC exchange use the USB dongle directly.

### 2. Cold-Boot USB Port Recovery (Rootless JNI `usbfs` Reset)
On Android 5.1 MT6735 head units, cold ignition power-on can leave USB Bluetooth dongle endpoints halted or return `cnt=0` cached interfaces until physically replugged.
* **Native `ioctl` Recovery (`usb_bt_reset_jni.c` / `UsbNativeReset.kt`):** Added a rootless C JNI helper that executes `USBDEVFS_RESET`, `USBDEVFS_CLEAR_HALT`, and `USBDEVFS_DISCONNECT` directly on the permitted `UsbDeviceConnection` file descriptor when `HCI_Reset` or `claimInterface` stalls on cold boot.
* **On-Screen Boot Telemetry:** Surfaced real-time dongle initialization and retry stages in `UsbAdapterRoute` for diagnostics without an attached laptop.

### 3. Hands-Free Wireless Auto-Connect
* Updated `AirPlayPersistence`, `BootReceiver`, and `DiPlayActivity` so the USB Bluetooth dongle initializes and reconnects to a paired iPhone automatically on head-unit boot and app startup.

### 4. Proton X50 Steering-Wheel Media Key Bridge
* **ConnectService Input Binding (`BridgeProvider`):** Binds to `com.malaysia.ConnectService.ServiceProxy` (`queryBinder("InputService")`) and registers via `IInputService.InputRegistCallback` for Proton X50 steering-wheel track keys **`200087`** (Next) and **`200088`** (Previous).
* **Focus & Pass-Through Gating:** Claims external media focus (`CurrentType = 6`), debounces duplicate hardware events, and dispatches track controls to `CarPlayMediaKeys` during active CarPlay sessions while returning `false` when inactive so stock OEM radio/Bluetooth controls continue working normally.

### 5. Single-Screen Standard CarPlay Performance Tuning
* Disabled secondary instrument cluster projection (`ClusterFlyController` / `KEY_CLUSTER_MEDIA_METADATA`) and defaulted video decoding to hardware-accelerated **H.264** instead of HEVC to ensure smooth frame pacing on the MT6735 SoC.


## What it does

- **Wired CarPlay** over a USB data cable
- **Wireless · car hotspot (Recommended)**: the head unit makes the hotspot, the iPhone joins it, paired over Bluetooth. Direct peer connection, highest stability. DiPlay reads the saved hotspot credentials, using 5 GHz when available.
- **Wireless · same Wi-Fi (Alternative / supported)**: the head unit and iPhone join the same Wi-Fi (supports iPhone personal hotspot, Android phone hotspot, home router or portable Wi-Fi), paired over Bluetooth. 0.4.5 defaults to IPv6 link-local handshake to bypass IPv4 ARP delays, enabling instant connection on the car with in-memory address family caching (usable as an alternative, though overall stability is subject to external network interference and is not as solid as direct car hotspot).
- **Touch responsiveness**: dedicated `TouchDispatchQueue` merges high-frequency `MOVE` events with hardware timestamps, eliminating scroll lag and frame drops.
- **Steering wheel** previous/next works. There is no play/pause key — that position is the head unit's screen-mirroring button.
- **Three-finger quick bar** over the CarPlay picture: disconnect, navigation audio stream, day/night, exit.
- **Instrument music card**: the current song's title and artist are mirrored to the Xingrui cluster (the cluster does not show cover art). Track changes and playback state follow more reliably, without mismatched songs or jumping back.

## Read this before installing

Wireless CarPlay uses the **UGREEN CM591 Bluetooth 5.3 Dongle**
Through testing, phone heats up quicker, and battery drain is imminent.
![CM951 Dongle](docs/screenshots/dongle.jpg)

Use a cable to avoid all of that. **Wired Carplay does not touch Bluetooth.**

## Install

The way to install the apk is similar to Xeon's Repo: https://github.com/xeon1989/Proton-X50-APK-Installer-ATLAS

### Which package

Use `DiPlay-For-ProtonX50` for normal installation.

## After it opens

**Car hotspot (Recommended, most stable).** Turn on Bluetooth and Wi-Fi on the phone, pair it with the car, keep the car hotspot on, then tap **Connect phone**. DiPlay reads the saved hotspot name and password; 5 GHz is used when the radio allows it.

**Same Wi-Fi (Alternative / supported).** Connect both the head unit and the iPhone to the same Wi-Fi (e.g. iPhone personal hotspot, Android phone hotspot, home router or portable Wi-Fi). Turn on Bluetooth and Wi-Fi on the phone, pair with the car, then tap **Connect phone**. 0.4.5 connects via IPv6 link-local instantly; if the head unit has not saved the Wi-Fi password, enter it once in the settings drawer. Note: same Wi-Fi is an alternative mode; its stability depends on channel congestion and routing, and is not as solid as direct car hotspot.

**Wired.** Tap **Connect with USB**, use a data cable in a data port. On the reference car an iPhone 17 Pro Max draws more current than the port supplies and reconnects; a powered hub avoids that.

**Three-finger swipe** on the CarPlay picture drops the quick bar. Audio stream changes take effect on the next connection. Exit asks twice (3 s window). The bar hides after 6 s (20 s while the channel strip is open), and a tap outside closes it.

**Settings.** The gear opens the half-screen drawer: wireless/wired, display and audio (music buffer: 300 / 500 / 1000 ms, **500 ms strongly recommended on Geely E01** to avoid driver write stalls and stuttering/rewinding), and system. Resolution, frame rate, icon size and music buffer need **Apply and reconnect** during a session; connection settings end the session and return home rather than reconnecting on their own.

**Appearance.** Dawn white (default), Sky blue, night. Day/night follows the car, the clock (18:00–06:00), or a manual choice.

## What has actually been tried

| Item | State |
|---|---|
| Steering wheel previous/next | ✅ Verified on the reference car |
| Wired USB picture | ✅ Shown on the reference car; power-related reconnects |
| Built-in Bluetooth wireless | ✅ Verified on reference car, connection stable |
| Same Wi-Fi mode | ✅ Verified on reference car (0.4.4 introduced, 0.4.5 IPv6 instant connect) |
| Touch responsiveness & dispatch | ✅ Dedicated TouchDispatchQueue merges events, verified smooth on car |
| Cockpit UI / drawer / quick bar | ✅ Verified on reference car at 1920×720, verified for long drives |
| Instrument music card | ✅ Car logs confirm title and artist reach the cluster (no cover art) |
| Calls / Bluetooth music after wireless takeover | ✅ Verified on car, working normally |
| Incoming calls, Siri, long trips, future iOS | ❌ Needs wider testing |


## Origin

A Geely fork of [programmerguohuajing/DiPlay-Legacy-Android](https://github.com/programmerguohuajing/DiPlay-Legacy-Android), which forks [shihabal3amri/DiPlay](https://github.com/shihabal3amri/DiPlay). Base: upstream **v0.2.7**. BYD cluster, HUD and battery code has been removed.

Repo Contributions:
1. Geely fork Repo : UI and core apk.
2. Legacy Android Repo : USB Dongle hook.

The receiver is based on [xcertplay](https://github.com/shilapi/xcertplay), GPL-3.0. The home and settings UI adapt [DiAuto](https://github.com/shihabal3amri/DiAuto), AGPL-3.0. Licences are in `docs/licenses`; keep the notices when redistributing a modified build.

The repository does not contain the signing key. The release APK carries an experimental accessory identity taken from public Carlinkit firmware; it is not an MFi identity issued for DiPlay, and future iOS acceptance is not guaranteed. Details: [build notes](docs/BUILD.md), [credits](docs/THIRD_PARTY_NOTICES.md).

## More
