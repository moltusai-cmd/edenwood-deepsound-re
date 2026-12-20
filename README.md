# Edenwood Deep Sound (`SP7412`) — Reverse Engineering, Silent Firmware Tools & Android App

Community research, tooling, and documentation for the **Edenwood Deep Sound (`SP7412`)** 4.1.2 Dolby Atmos wireless home theater system (OEM **RSR** platform, sibling of the **Loewe We.BOOST** and **Hisense HT SATURN**).

> **Legal Notice:** This repository contains **NO** proprietary firmware, flash dumps, bootloaders, audio prompts (`.mp3`/`.wts`), or vendor PDF manuals. All scripts operate strictly on dumps extracted from hardware you own or reference packages you supply yourself.

> **Safety Warning:** **NEVER** flash a satellite firmware (`sp7412r*.ufw` or satellite sector patches) onto the **subwoofer** — it uses a different amplifier (`TAS5548`). Always back up your own flash twice and verify matching SHA-256 checksums before writing anything.

---

## Table of Contents

1. [Project Status](#1-project-status)
2. [Hardware Architecture & Sibling Comparison](#2-hardware-architecture--sibling-comparison)
3. [Silencing the Wakeup Beep (`fl_edw.mp3`)](#3-silencing-the-wakeup-beep-fl_edwmp3)
4. [Flash Layout & Channel Role Persistence](#4-flash-layout--channel-role-persistence)
5. [Android BLE Control & Auto-Calibration App](#5-android-ble-control--auto-calibration-app)
6. [BR30 (`WS201_MOD_V03`) Radio Module Recovery](#6-br30-ws201_mod_v03-radio-module-recovery)
7. [Factory USB HID `AT+` & `RsrTest.rsc` Diagnostics](#7-factory-usb-hid-at--rsrtestrsc-diagnostics)
8. [Repository Layout](#8-repository-layout)
9. [Credits & External References](#9-credits--external-references)

---

## 1. Project Status

| Area | Status | Notes |
| --- | --- | --- |
| **Satellite wakeup beep fix (`fl_edw.mp3`)** | **Hardware-verified on all 4 satellites (`FL`, `FR`, `SL`, `SR`)** | Pure single-slot USB `.ufw` (no `RSR_MULTI_PACKAGE` trailer) removes the 100%-volume beep without opening the speakers or touching the `BR30` radio module. |
| **STM32F4 `MB997B` UBOOT dongle** | **Hardware-verified** | Enters `BR28UBOOT1.00` on `JL701N` via `USB_KEY` (`0x16EF`) + `1 ms` SOF train for lossless 2 MiB dumps and 12 KiB surgical patches. |
| **`WS201_MOD_V03` (`BR30`) Plan B recovery** | **Hardware-verified on `FL`** | Reconstructs the 8 KiB boot sector using official `uboot_lrc.boot` + `PLL_SRC=LRC` while preserving the intact Edenwood `v12` radio app (`RX_RSR_2T4R6R_8CH_12_240618`). See [docs/br30_recovery.md](docs/br30_recovery.md). |
| **Android BLE app (`RC-B`)** | **Hardware-verified on real dongle** | Kotlin / Jetpack Compose app supporting full remote control, per-channel gain/distance, and FFT + GCC-PHAT acoustic auto-calibration. See [android_app/README.md](android_app/README.md). |
| **Factory USB HID `AT+` diagnostics** | **Hardware-verified (read-only)** | Reads versions, role (`FL`/`FR`/`SL`/`SR`), active radio ID, EEPROM ID, and pairing state via Usage Page `0xFF02`. See [docs/hid_protocol.md](docs/hid_protocol.md). |
| **TX dongle `con_edw.mp3` prompt** | Identified (not yet patched) | Static analysis proves `con_edw.mp3` is never called by satellite firmware; the TX dongle injects it onto channel 0 (`FL`) only. |

---

## 2. Hardware Architecture & Sibling Comparison

The Edenwood Deep Sound (`SP7412`) is built on the OEM **RSR** `rsr_syslib` (`2023-Oct-25`) platform, shared with **Loewe We.BOOST** (`we412*`) and **Hisense HT SATURN** (`u412*`).

### Dongle (TX — HDMI eARC / USB-C / Bluetooth)
- **USB VID:PID:** `4c4a:4155` (*Jieli Technology USB Composite Device*)
- **Main SoC / BT / USB:** Jieli `AC701N` (`BR28` / PI32v2, 2 MiB SPI flash, chip key `0xFFFF`)
- **HDMI eARC receiver:** ITE `IT6622` (I2C)
- **Dolby Atmos DSP:** Sunplus `SPAx` (UART)
- **5.8 GHz wireless transmitters:** 4× Beken `BK5813` (`BK58_T1S`, `BK58_T1M`, `BK58_T2S`, `BK58_T2M`)
- **Linux USB interfaces:** USB Audio (`snd-usb-audio`, 48 kHz/16-bit), HID Consumer, vendor HID Usage Page `0xFF02`

### Satellites (RX — `FL`, `FR`, `SL`, `SR`)
- **Main SoC:** Jieli `JL701N` (`BR28`, Boot ROM `BR28UBOOT1.00`, chip key `0xFFFF`)
- **SPI NOR flash:** Puya `P25Q16` (`0x856015`, 2 MiB) on SPI0
- **Amplifier DSP:** `ACM8625`
- **Channel role & pairing EEPROM:** external I2C `eeprom_24c02`
- **5.8 GHz wireless daughterboard (`WS201_MOD_V03`, `2023-12-7`):**
  - RF transceiver: Beken `BK5813` (16.000 MHz crystal)
  - Radio MCU: Jieli `BR30` (`AC697N`/`AD697N`, re-marked `CC2538`, chip key `0xD00F`, internal 512 KiB `P25Q40` flash `0x856013`, 12.000 MHz crystal)
- **Rear `SERVICE` port:** USB-A female in USB Host mode (**outputs +5 V** — never connect its red `+5 V` wire to a PC USB `+5 V` rail)
- **Observed stock versions:** `MCU_Version=1.27`, `RSR_Version=1.01`, `A_Version=1.01`, `Wls_Version=12` (`RX_RSR_2T4R6R_8CH_12_240618`), build date `Feb 03 2023` / `Sep 18 2024`

### Subwoofer (SUB)
- **SoC:** Jieli `JL701N` + `WS201_MOD_V03` (`BK58_RX`) + **`TAS5548`** amplifier *(do not flash satellite firmware onto the subwoofer)*

### Comparison vs Loewe We.BOOST & Hisense HT SATURN

| Feature | Edenwood `SP7412` | Loewe We.BOOST (`we412*`) | Hisense HT SATURN (`u412*`, V40) |
| --- | --- | --- | --- |
| **RX firmware date** | Sep 2024 (`v1.27`) | Mar 2026 | Aug 2025 |
| **Radio firmware (`Wls_Version`)** | **`12`** (`240618`) | `0x1A` (`250712`) — incompatible with `v12` TX | Older/different variant |
| **RX wakeup beep (`fl_edw.*` / `fl.*`)** | Called (`fl_edw.mp3`) | Removed upstream | Called (`fl.*`) |
| **RX link debounce** | No | Yes (`lose disp delay`) | No |
| **TX DSP / codecs** | Dolby Atmos | Adds `DTS:X`, `DTS-HD MA`, `DTS Virtual:X`, `DTS Neo`, `TrueHD/MAT`, `spupdate.bin` (~7 MiB) | Adds `DTS:X`, `DTS Virtual:X`, Atmos |
| **TX calibration / app** | BLE `RC-B` (covered by our Android app) | Room calibration, Night mode, LipSync delay, Loewe CEC | ConnectLife BLE app, Room calibration |
| **UFW packaging** | Our pure single-slot UFW matches Saturn | `RSR_MULTI_PACKAGE` (includes `rx.ota` + `spupdate.bin`) | Pure single-slot UFW (`len == imgsize`) |

> **Do NOT cross-flash** `we412.ufw` or `u412u.ufw` onto the Edenwood dongle — the wireless protocol version (`0x1A` vs `12`), DSP binary, CEC rules, and remote mappings differ.

### Why `con_edw.mp3` Only Plays on `FL`
Full disassembly of the `SP7412` satellite firmware (`app.bin` and its LZ4 image) proves that **`fl_edw.mp3` is the only `*_edw.mp3` prompt referenced by the satellites** (`0x6007044`). The strings `con_edw`, `pair_edw`, `disc_edw`, and `index.idx` never appear in satellite code (RSR simply bundles the same shared `tone` pack into every device).

`con_edw.mp3` is played by the **TX dongle** and injected onto **channel 0 (`FL`) only** inside the 8-channel wireless stream — a standard multi-speaker design choice to avoid echo across all four corners of the room.

---

## 3. Silencing the Wakeup Beep (`fl_edw.mp3`)

Stock satellites play `fl_edw.mp3` (`4 452` bytes) at **100% volume** when re-linking to the dongle (e.g., when a TV wakes up at night). [tools/firmware/patch_fl_edw.py](tools/firmware/patch_fl_edw.py) replaces it with a valid `344`-byte silent MPEG v2.5 11.025 kHz / 24 kbps JntStereo MP3, zeroes the rest of the slot, and recalculates all JLFS CRC-16/XMODEM checksums.

Only **3 986 bytes** change across the entire 2 MiB flash image, strictly isolated to 3 sectors:
- `0x06c000` (4 KiB): `tone` and `fl_edw.mp3` directory headers
- `0x0ad000..0x0aefff` (8 KiB): `fl_edw.mp3` payload

### Method 1 (Recommended — No Soldering): Pure Single-Slot USB `.ufw`

Validated on **all 4 satellites (`FL`, `FR`, `SL`, `SR`)**.

When `file_len == imgsize` (i.e., **no `RSR_MULTI_PACKAGE` trailer**), `SP7412 v1.27` takes the `UPG_FILE_CHECK_ORIGINAL_UFW` code path and performs **only** the `JL701N` self-upgrade — completely bypassing the `BK58_RX` / `BR30` updater.

1. Dump at least one stock `SP7412` satellite using Method 2's read-only dump step (`dump.sh`), or start from your existing verified 2 MiB dump.
2. Patch `fl_edw.mp3` to silence:
   ```bash
   python3 tools/firmware/patch_fl_edw.py \
       --input local_backups/dumps/sp7412rx_fl_dump1.bin \
       --output-dir out_silent
   ```
   *(For a dump from `FR`/`SL`/`SR` whose `VM` sector differs from the reference `FL` SHA-256, add `--skip-sha-check`.)*
3. Package a **pure single-slot** `.ufw` using a reference `JL701N` `.ufw` (e.g., `we412rx.ufw`) solely for its standard Jieli `ota.bin` / `isd_config.ini` / `flash2` root directory metadata:
   ```bash
   python3 tools/firmware/build_pure_silent_ufw.py \
       --silent-bin out_silent/sp7412rx_silent.bin \
       --template-ufw /path/to/we412rx.ufw \
       --output out_silent/sp7412r_pure_silent.ufw
   ```
   The script verifies `imgsize == file_len`, confirms `RSR_MULTI_PACKAGE` magic is **absent**, and validates every CRC-16.
4. Copy `out_silent/sp7412r_pure_silent.ufw` to the root of a **FAT32** USB stick renamed as **`sp7412r.ufw`**, run `sync`, verify its SHA-256, and unmount cleanly.
5. Insert the USB stick into the `SERVICE` port of **one satellite at a time** (`FL`, `FR`, `SL`, `SR`), wait ~10–15 s for update + reboot, then confirm solid white LED, green dongle sync, no wakeup beep, and normal audio.

> **Never** plug this USB stick into the **subwoofer**.

### Method 2 (Direct Hardware Flash — 12 KiB Surgical Patch via STM32)

Requires an **STM32F4DISCOVERY (`MB997B`)** running [stm32_jl_dongle/](stm32_jl_dongle/README.md) and [`kagaimiq/jl-uboot-tool`](https://github.com/kagaimiq/jl-uboot-tool) cloned at `./jl-uboot-tool/` (with its `.venv`).

1. **Cut and isolate the red `+5 V` wire** on the speaker `SERVICE` USB cable. Keep **GND** connected continuously between satellite, STM32, and PC.
2. Arm `BR28UBOOT1.00` using the STM32 (`PB0 = D+` green, `PB1 = D-` white); once the orange/green LED indicates completion, switch `D+`/`D-` directly to a **direct PC USB port** (avoid Single-TT hubs such as `FE1.1s` / `GL850G`). Linux detects `4c4a:3442 BR28UBOOT1.00` (`/dev/sg0`).
3. Take a double-verified 2 MiB backup:
   ```bash
   sudo tools/firmware/dump.sh /dev/sg0 sp7412rx_fl
   ```
4. Build the 12 KiB sector patches with `tools/firmware/patch_fl_edw.py` (see Method 1, step 2).
5. Flash safely (verifies stock sectors before writing, reads back and checks SHA-256 before rebooting):
   ```bash
   sudo tools/firmware/flash_silent.sh /dev/sg0 out_silent
   ```
6. To revert to stock at any time:
   ```bash
   sudo tools/firmware/restore_stock.sh /dev/sg0 out_silent
   ```

---

## 4. Flash Layout & Channel Role Persistence

### `JL701N` 2 MiB SPI Flash (`SP7412` Satellite)
- `0x000000..0x000fff` — JLFS root table (`PID="AC701N_RSR_T"`, `VID="0.01"`, `uboot.boot`, `isd_config.ini`, `app_dir_head`, `key_mac`)
- `0x001000..0x00101f` — Bank header (`jl_enc(0xFFFF)`: `hcrc`, `dcrc`, `raw_crc`, `bank_len = 0x0b016a`)
- `0x001020..0x0b1fff` — Active Bank A, SFC-encrypted in 32-byte blocks (`key = 0xFFFF ^ (offset >> 2)`):
  - `app_area_head` (`0x1020`, len `0x6b96c`): `app.bin`, `VM`, `PRCT`, `BTIF` (`0x1fe000`)
  - `tone` (`0x06c98c`, `268 976` B): `index.idx`, `.wts`, and 18 `.mp3` files including `fl_edw.mp3` (`0x0ad2cc..0x0ae430`, `4 452` B stock)
  - `cfg_tool.bin` (`0x0ae43c..0x0b118a`)
- `0x0f8020..0x1effff` — Bank B (blank `0xFF` from factory)
- `0x1f0000..0x1f7fff` — `VM` (non-volatile user state)

### Why Satellite Roles (`FL`/`FR`/`SL`/`SR`) Survive Flashing
Comparing stock 2 MiB dumps of `FL` and `FR` shows **only 3 differing bytes**, all inside `VM` (`0x1f0004`, `0x1f0008`, `0x1f000a`) — zero bytes differ in code or resources. Channel role (`0x11`=`FL`, `0x12`=`FR`, `0x14`=`SL`, `0x15`=`SR`) and wireless pairing IDs (`native_id`, `pair_id`) are stored in the dedicated external I2C **`eeprom_24c02`**, verified untouched before and after flashing via `tools/hid/read_speaker_at.py`.

---

## 5. Android BLE Control & Auto-Calibration App

Located in [android_app/](android_app/README.md) — Kotlin + Jetpack Compose + Material 3 (`minSdk 26`, `targetSdk 34`).

- Controls the dongle over BLE GATT (`RC-B`, Manufacturer ID `0x5352` `"RS"`).
- Features: Connection manager (with *Release BLE* button for the physical remote), Remote/DSP controls, per-channel gain (`-5..+5`) and distance (`0.0..10.0 m`) sliders, **acoustic auto-calibration** (48 kHz raw mic, FFT band SPL leveling + **GCC-PHAT** logarithmic chirp delay estimation), and live BLE console.
- Standalone Python BLE utilities: [tools/ble/ble_scan.py](tools/ble/ble_scan.py) and [tools/ble/ble_probe.py](tools/ble/ble_probe.py) (`bleak`).

---

## 6. BR30 (`WS201_MOD_V03`) Radio Module Recovery

During early development, an obsolete multi-package prototype (`RSR_MULTI_PACKAGE` with `sub[1]` left as `0xFF`) erased sector `0x01000..0x01fff` of `FL`'s `BR30` (`WS201_MOD_V03`) radio chip. Forensic analysis showed the actual Edenwood `v12` radio firmware (`0x02000..0x19ac4`) remained 100% intact, and rebuilding just the 8 KiB boot sector using the official `BR30` LRC bootloader (`tools/firmware/build_br30_planb.py`) **fully resurrected `FL` without touching `FR`**.

Full post-mortem, **inverted `CN1` silkscreen warning (`DP`/`DN` swapped on PCB!)**, `BR30` forensic map, and step-by-step recovery guide: [docs/br30_recovery.md](docs/br30_recovery.md).

---

## 7. Factory USB HID `AT+` & `RsrTest.rsc` Diagnostics

- Read-only `AT+` HID status reader (`4c4a:4155`, Usage Page `0xFF02`): [tools/hid/read_speaker_at.py](tools/hid/read_speaker_at.py)
- Passive `55 AA` / `URSRCIS` HID tool: [tools/hid/hid_rsr_tool.py](tools/hid/hid_rsr_tool.py)
- Safe read-only version query script for FAT32 USB stick: [tools/usb_rsc/RsrTest.rsc](tools/usb_rsc/RsrTest.rsc) (`CMD:VER` → writes `version.txt`)
- Optional PI32v2 I2C diagnostic patch (`AT+77` / `AT+7A`): [pi32v2_patch/README.md](pi32v2_patch/README.md)
- Full protocol documentation: [docs/hid_protocol.md](docs/hid_protocol.md)

---

## 8. Repository Layout

```text
.
├── README.md                          # Main project documentation (this file)
├── LICENSE                            # MIT License
├── .gitignore                         # Excludes all firmware, dumps, audio, caches
├── docs/
│   ├── br30_recovery.md               # WS201_MOD_V03 (BR30) post-mortem & Plan B recovery
│   └── hid_protocol.md                # Factory HID AT+, 55 AA, and URSRCIS reference
├── tools/
│   ├── firmware/
│   │   ├── patch_fl_edw.py            # Surgical fl_edw.mp3 silence patcher (JL701N)
│   │   ├── build_pure_silent_ufw.py   # Pure single-slot silent UFW builder (no RMP)
│   │   ├── build_br30_planb.py        # 8 KiB BR30 LRC boot recovery image builder
│   │   ├── extract_tones.py           # Extract tones from .ufw or raw 2 MiB dump
│   │   ├── dump.sh                    # Double SHA-256 verified 2 MiB UBOOT dump
│   │   ├── flash_silent.sh            # Pre-checked 12 KiB silent flash script
│   │   └── restore_stock.sh           # Restore 12 KiB stock sectors
│   ├── hid/
│   │   ├── read_speaker_at.py         # Read-only HID AT+ status reader
│   │   └── hid_rsr_tool.py            # Passive 55 AA / URSRCIS HID inspector
│   ├── ble/
│   │   ├── ble_scan.py                # BLE scanner highlighting RSR service
│   │   └── ble_probe.py               # Read-only RC-B status probe
│   └── usb_rsc/
│       └── RsrTest.rsc                # Safe USB CMD:VER version query
├── stm32_jl_dongle/
│   ├── README.md                      # MB997B wiring, LED codes, build & flash
│   ├── main.c                         # Bare-metal BR28 USB_KEY (0x16EF) + SOF driver
│   ├── stm32f407.ld                   # Linker script
│   └── Makefile                       # arm-none-eabi-gcc build
├── pi32v2_patch/
│   ├── README.md                      # Optional AT+77/AT+7A I2C diag patch docs
│   ├── patch_pi32v2.py                # Static PI32v2 patch builder
│   ├── scanner.S                      # AT+77 I2C address scanner assembly
│   └── ota.S                          # AT+7A register reader assembly
└── android_app/
    ├── README.md                      # Android app build, features, BLE protocol
    └── ...                            # Gradle / Kotlin / Jetpack Compose project
```

*(Personal dumps, generated `.ufw` files, and third-party clones live in git-ignored folders such as `local_backups/`, `jl-uboot-tool/`, and `pi32v2-isa/`.)*

---

## 9. Credits & External References

- [`kagaimiq/jl-uboot-tool`](https://github.com/kagaimiq/jl-uboot-tool) — Jieli USB UBOOT read/write/reset tool
- [`kagaimiq.github.io/jielie`](https://kagaimiq.github.io/jielie/datafmt/newfw.html) — Jieli firmware and `isd_config.ini` format documentation
- [`jvitkauskas/pi32v2-isa`](https://github.com/jvitkauskas/pi32v2-isa) — PI32v2 assembler, linker, and disassembler
- [`Bluicie/ha-edenwood-deepsound`](https://github.com/Bluicie/ha-edenwood-deepsound) — Hardware-verified `RC-B` BLE GATT protocol
- [`Jieli-Tech/fw-AC63_BT_SDK`](https://github.com/Jieli-Tech/fw-AC63_BT_SDK) — Official `BR30` `uboot_lrc.boot` reference
