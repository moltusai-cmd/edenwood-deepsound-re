# Android App — Edenwood Deep Sound (`SP7412` / `RC-B`)

Kotlin / Jetpack Compose app to control the **Edenwood Deep Sound (`RC-B`)** dongle over Bluetooth Low Energy and run **multi-channel acoustic auto-calibration** using the phone's microphone.

## BLE GATT Protocol (`RC-B`)

Aligned with the hardware-verified protocol ([Bluicie/ha-edenwood-deepsound](https://github.com/Bluicie/ha-edenwood-deepsound)):

- **BLE advertising name:** `RC-B` (`EDENWOOD DEEP SOUND` is classic A2DP audio only)
- **Manufacturer ID:** `0x5352` (`"RS"`), payload `RRC2405`
- **Service UUID:** `8283822d-1992-9364-6566-2d6676698267`
- **Single characteristic:** `82838219-9293-6465-6667-738350524951` (Write, WriteNoResp, Notify, CCCD `0x2902`)
- **Single connection limit:** the dongle accepts only one BLE connection at a time. While the physical remote's screen is awake, `RC-B` stops advertising. Use the **Release BLE** button in the app to disconnect cleanly for the remote.
- **Frame format:** `[0x5A, LEN, TYPE, ...payload, SUM]` where `LEN = len(TYPE + payload + SUM)` and `SUM = sum(bytes[:-1]) & 0xFF`.
- **Full status (`0x40`):** 25-byte payload pushed automatically after subscribing (manual request: `5A 02 10 6C`). Incremental updates use `0x41..0x5F`; channel echoes use `0x60`/`0x61`.
- **Commands:**
  - `0x10`: `GET_STATUS` (`5A 02 10 6C`)
  - `0x11 03 08`: Power toggle (`5A 04 11 03 08 7A`)
  - `0x12 <src>`: Source (`0x03` BT, `0x05` Line In, `0x06` USB, `0x07` HDMI eARC; `0x02` = Standby in status)
  - `0x13 <id> <val>`: `0x01` Volume (`/2`, 0..50), `0x02` Mute, `0x04` Bass (`val+5`), `0x07` Surround (`val+5`), `0x08` Mode (`0x00` Cinema, `0x01` Music, `0x03` Standard)
  - `0x14 <ch 1..6> <val+5>`: Per-channel gain (`-5..+5`)
  - `0x15 <ch 1..6> <dm>`: Per-channel distance (`0.0..10.0 m`)

## Features

1. **BLE GATT Connection:** auto-detects `RC-B` / `0x5352` (`RS`), *Show all* toggle, and *Release BLE* button.
2. **Remote & DSP:** Power toggle, Volume `VOL00..VOL100` (step 2), Mute, Sources, Modes (Cinema / Music / Standard), Bass (`-5..+5`), Surround / `SAT VOL` (`-5..+5`).
3. **Channels (`1..6`):** individual gain (`-5..+5`) and distance (`0.0..10.0 m`) sliders.
4. **Acoustic Auto-Calibration (Android Microphone):**
   - Raw 48 kHz capture (`UNPROCESSED` / `VOICE_RECOGNITION`) without AGC.
   - Band-limited FFT SPL analysis (`220–4800 Hz` satellites, `38–125 Hz` subwoofer) recommending gains clamped to `-5..+5`.
   - Relative arrival time via **GCC-PHAT** cross-correlation on a logarithmic chirp (`Δt × 343 m/s` relative to `FL`) recommending distances in `0.0..10.0 m`.
5. **BLE Console:** live raw `0x40` status (25 bytes), `0x10`/`0x11`/`0x14`/`0x15` shortcuts, structured/raw hex sender, and TX/RX log.

## Build, Test & Install

Requires **JDK 21**, **Gradle 8.7+**, and **Android SDK 34**.

```bash
cd android_app
JAVA_HOME=/path/to/jdk-21 \
ANDROID_HOME=/path/to/android-sdk \
gradle --no-daemon testDebugUnitTest assembleDebug
```

- Output APK: `android_app/app/build/outputs/apk/debug/app-debug.apk`
- Unit tests: 5/5 passing (`CalibrationAndProtocolTest`, including real `RC-B` captures)
- Install over USB:
  ```bash
  adb install -r android_app/app/build/outputs/apk/debug/app-debug.apk
  ```

> **Note for Linux BlueZ users:** `Device1.Connect()` can time out on `RC-B` due to advertising flags (`0x0A` without `BR/EDR Not Supported`), while Android `connectGatt(..., TRANSPORT_LE)` connects reliably.
