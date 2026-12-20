# STM32F4DISCOVERY (`MB997B`) Jieli `BR28` USB_KEY Dongle

Bare-metal firmware for an **STM32F407VGT6** (`STM32F4DISCOVERY` / `MB997B`) that arms the Jieli **`BR28` (`JL701N` / `AC701N`)** MaskROM bootloader (`4c4a:3442 BR28UBOOT1.00`) by sending the `0x16EF` `USB_KEY` pattern followed by a 1.000 ms SOF train.

## Wiring

> **Safety:** Cut and isolate the **red `+5 V` wire** on the speaker `SERVICE` USB cable. The speaker's `SERVICE` port is a USB Host that outputs `+5 V`.

| STM32F407 Pin | Wire | Signal |
| --- | --- | --- |
| `GND` | Black | Common `GND` (satellite ↔ STM32 ↔ PC) |
| `PB0` | Green | USB `D+` |
| `PB1` | White | USB `D-` |

## LED Status Codes

| LED | Pin | Meaning |
| --- | --- | --- |
| Blue | `PD15` | Armed / transmitting `0x16EF` bursts |
| Orange | `PD13` | `D+` pull-up detected, transmitting `1 ms` SOF train |
| Green | `PD12` | Done — `PB0`/`PB1` switched to Hi-Z (safe to connect PC `D+`/`D-`) |
| Red | `PD14` | HSE crystal fallback warning |

## Build & Flash

Requires `arm-none-eabi-gcc` and `st-flash` (`stlink`):

```bash
make -C stm32_jl_dongle clean all
make -C stm32_jl_dongle flash
```

## Usage

1. Power on the satellite with `PB0`/`PB1`/`GND` attached.
2. Wait for the STM32 LED to turn **solid green** (`PD12`).
3. Move `D+` and `D-` directly to a **PC root USB port** (avoid Single-TT hubs like `FE1.1s` / `GL850G`).
4. Verify `lsusb` shows `4c4a:3442 BR28UBOOT1.00`, then use [tools/firmware/dump.sh](../tools/firmware/dump.sh) or [tools/firmware/flash_silent.sh](../tools/firmware/flash_silent.sh).
