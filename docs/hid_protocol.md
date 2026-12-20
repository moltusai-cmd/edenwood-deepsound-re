# Factory USB HID & RSR Protocol Reference (`SP7412`)

This document summarizes the USB HID protocol observed on the **Edenwood Deep Sound (`SP7412`)** (`4c4a:4155`, HID Usage Page `0xFF02`, 64-byte reports) from both static analysis of the `JL701N` satellite firmware and read-only hardware testing.

---

## 1. Transport

- **USB VID:PID:** `4c4a:4155` (*Jieli Technology USB Composite Device*)
- **HID Usage Page:** `0xFF02` (report descriptor starts with `06 02 FF`)
- **Report size:** 64 bytes (65-byte write buffer with leading `0x00` report ID on Linux `hidraw`)

---

## 2. Read-Only Factory `AT+` Protocol (Hardware-Verified)

Handled by the ASCII `AT+` dispatcher in the `SP7412` `JL701N` firmware (`0x60078d6`). Verified in read-only mode using [tools/hid/read_speaker_at.py](../tools/hid/read_speaker_at.py):

- **Host → Device:** 65 bytes (`0x00` + ASCII command zero-padded to 64 bytes)
- **Device → Host:** 64-byte ASCII reply

| Query | Description | Example reply (anonymized) | Decoded meaning |
| --- | --- | --- | --- |
| `AT+76` | Firmware versions & channel role | `'01011b02010103010104000c050011 '` | `MCU=1.27`, `RSR=1.01`, `A=1.01`, `Wls_Version=12`, `Role=0x11` (`FL`) |
| `AT+80` | Active radio ID (`BK58_RX`) | `'Get PAIR ID:<brand><native><junk> '` | `brand_id` (2 B), `native_id` (2 B); `00000000` if `BR30` is unresponsive |
| `AT+88` | Stored EEPROM ID (offset 32) | `'Get PAIR ID:<native><pair>ff<crc> '` | External `eeprom_24c02` `native_id`, `pair_id`, and checksum |
| `AT+85=N` | EEPROM slot N info (flag 96 + offset 32) | `'Get EEP INF:00ff<native><pair> '` | `EEPROM[96]=0x00` (normal slot intact) |
| `AT+85=T` | EEPROM slot T info (flag 96 + offset 39) | `'Get EEP INF:00ffffffffff '` | `EEPROM[39]` empty (normal) |
| `AT+83` | Wireless pairing state | `'Get PAIR state:00 '` | `00` = unpaired, non-zero = paired |

Role codes: `0x11`=`FL`, `0x12`=`FR`, `0x13`=`SW`, `0x14`=`SL`, `0x15`=`SR`, `0x16`=`CE`, `0x17`=`SUB`.

> **Caution:** Write-capable `AT+` commands exist in firmware (`AT+79=11..15` sets role in `EEPROM[14]`; `AT+81=NNNNPPPP` writes `native_id`/`pair_id` into `BK58_RX` and `EEPROM[32]`). They are intentionally **not** implemented in `read_speaker_at.py`.

---

## 3. Binary `55 AA` Framing & `URSRCIS` Transaction

The firmware helper functions at `0x600e942` and `0x600e9b0` construct 64-byte reports with the layout:

```text
55 AA | LEN (= payload_length + 4) | CMD | payload...
```

Confirmed `URSRCIS` identifier payload (17 bytes, static analysis):

```text
fe 55 52 53 52 43 49 53 fe cd 74 a6 20 19 08 08 72
```

- `0x08`: send `URSRCIS` identifier
- `0x0A`: query `URSRCIS` identifier

Inspect passively using [tools/hid/hid_rsr_tool.py](../tools/hid/hid_rsr_tool.py) (read-only by default; writes require both `--execute` and `--ursrcis-send`).

---

## 4. ASCII RSR Dispatcher Tokens (USB `.rsc` / Static Inventory)

The dispatcher string pool lists these ASCII command tokens:

| Token | Internal path | Purpose | Safety |
| --- | --- | --- | --- |
| `VER` | `CMD->version` | Write `version.txt` to USB | Safe (provided as [tools/usb_rsc/RsrTest.rsc](../tools/usb_rsc/RsrTest.rsc)) |
| `SID` | `CMD->set_TsetID` | Sets test ID | Do not run |
| `T_REC` / `R_REC` | TX / RX reconnect | Reconnect radio | Test only |
| `RST` | `CMD->RST` | Reset / factory path | Do not run |
| `FLA` | `CMD->flat` | Factory / flat mode | Do not run |
| `PAI` | `CMD->pair` | Pairing | Do not run blindly |
| `CFL`/`CFR`/`CSL`/`CSR`/`CSW`/`CSUB` | `setChnnl_*` | Reassign speaker channel role | **Factory only — never run on paired speakers** |

> No validated `LOG` or `DUMP` command exists over HID; firmware logs route only to UART/ROM.
