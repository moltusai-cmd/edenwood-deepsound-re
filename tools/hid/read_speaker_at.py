#!/usr/bin/env python3
"""Read-only HID status reader for the Edenwood Deep Sound SP7412 speaker.

Targets USB VID:PID 4c4a:4155, HID Usage Page 0xFF02 (64-byte reports).
Sends only non-modifying ASCII AT+ status queries discovered in the speaker
firmware (AT+76, AT+80, AT+88, AT+85=N, AT+85=T, AT+83) and decodes replies.
"""

import argparse
import glob
import os
import select
import sys
import time
from typing import List, Optional, Tuple


TARGET_HID_ID = "00004C4A:00004155"
TARGET_REPORT_PREFIX = b"\x06\x02\xff"
REPORT_SIZE = 64

ROLE_NAMES = {
    0x11: "FL (Front Left)",
    0x12: "FR (Front Right)",
    0x13: "SW (Subwoofer)",
    0x14: "SL (Surround Left)",
    0x15: "SR (Surround Right)",
    0x16: "CE (Center)",
    0x17: "SUB",
}

READ_ONLY_QUERIES: List[Tuple[str, str]] = [
    ("AT+76", "Firmware versions & channel role"),
    ("AT+80", "Active radio ID (BK58_RX)"),
    ("AT+88", "Stored EEPROM ID (offset 32)"),
    ("AT+85=N", "EEPROM slot N info (flag 96 + offset 32)"),
    ("AT+85=T", "EEPROM slot T info (flag 96 + offset 39)"),
    ("AT+83", "Wireless pairing state"),
]


def find_jieli_hidraw() -> Optional[str]:
    for sys_dir in sorted(glob.glob("/sys/class/hidraw/hidraw*")):
        name = os.path.basename(sys_dir)
        uevent_path = os.path.join(sys_dir, "device", "uevent")
        rdesc_path = os.path.join(sys_dir, "device", "report_descriptor")
        try:
            with open(uevent_path, "r", encoding="utf-8", errors="replace") as f:
                uevent = f.read()
            with open(rdesc_path, "rb") as f:
                rdesc = f.read()
        except OSError:
            continue
        if TARGET_HID_ID in uevent.upper() and rdesc.startswith(TARGET_REPORT_PREFIX):
            return f"/dev/{name}"
    return None


def build_at_report(cmd: str) -> bytes:
    raw = cmd.encode("ascii")
    if len(raw) > REPORT_SIZE:
        raise ValueError(f"Command too long ({len(raw)} > {REPORT_SIZE}): {cmd!r}")
    return raw.ljust(REPORT_SIZE, b"\x00")


def strip_report(data: bytes) -> bytes:
    if len(data) == REPORT_SIZE + 1 and data[0] == 0:
        return data[1:]
    return data


def read_replies(fd: int, timeout: float) -> List[bytes]:
    replies: List[bytes] = []
    deadline = time.monotonic() + max(0.0, timeout)
    while True:
        rem = deadline - time.monotonic()
        if rem <= 0:
            break
        rlist, _, _ = select.select([fd], [], [], rem)
        if not rlist:
            break
        try:
            chunk = os.read(fd, 128)
        except BlockingIOError:
            continue
        except OSError as exc:
            print(f"[!] Read error: {exc}", file=sys.stderr)
            break
        if not chunk:
            break
        replies.append(strip_report(chunk))
    return replies


def parse_hex_tail(text: str) -> Optional[bytes]:
    parts = text.split(":", 1)
    payload = parts[1].strip() if len(parts) == 2 else text.strip()
    cleaned = "".join(ch for ch in payload if ch in "0123456789abcdefABCDEF")
    if len(cleaned) >= 2 and len(cleaned) % 2 == 0:
        return bytes.fromhex(cleaned)
    return None


def decode_reply(cmd: str, report: bytes) -> None:
    ascii_part = report.split(b"\x00", 1)[0].decode("ascii", errors="replace")
    print(f"    RAW HEX : {report[:28].hex(' ')} ...")
    print(f"    ASCII   : {ascii_part!r}")

    parsed = parse_hex_tail(ascii_part)
    if cmd == "AT+76":
        # 15-byte TLV sequence encoded as ASCII hex:
        # [01 mcu_maj mcu_min] [02 rsr_maj rsr_min] [03 a_maj a_min] [04 wls_hi wls_lo] [05 role_hi role_lo]
        if parsed and len(parsed) >= 15 and parsed[0] == 0x01 and parsed[12] == 0x05:
            mcu_maj, mcu_min = parsed[1], parsed[2]
            rsr_maj, rsr_min = parsed[4], parsed[5]
            a_maj, a_min = parsed[7], parsed[8]
            wls = int.from_bytes(parsed[10:12], "big")
            role = parsed[14]
            print(
                f"    DECODED : MCU={mcu_maj}.{mcu_min:02d}  "
                f"RSR={rsr_maj}.{rsr_min:02d}  A={a_maj}.{a_min:02d}  "
                f"Wls_Version={wls}  Role=0x{role:02x} ({ROLE_NAMES.get(role, 'unknown')})"
            )
    elif cmd == "AT+80":
        # "Get PAIR ID:" followed by 6 bytes as ASCII hex: [brand:2][native:2][pair:2]
        if parsed and len(parsed) >= 6:
            brand = int.from_bytes(parsed[0:2], "big")
            native = int.from_bytes(parsed[2:4], "big")
            pair = int.from_bytes(parsed[4:6], "big")
            print(
                f"    DECODED : brand=0x{brand:04x}  native=0x{native:04x}  pair=0x{pair:04x}"
            )
    elif cmd == "AT+88":
        # "Get PAIR ID:" followed by 6 bytes as ASCII hex: [native:2][pair:2][pad:1][crc:1]
        if parsed and len(parsed) >= 6:
            native = int.from_bytes(parsed[0:2], "big")
            pair = int.from_bytes(parsed[2:4], "big")
            pad = parsed[4]
            crc = parsed[5]
            print(
                f"    DECODED : EEPROM[32] -> native=0x{native:04x}  pair=0x{pair:04x}  "
                f"pad=0x{pad:02x}  crc=0x{crc:02x}"
            )
    elif cmd in ("AT+85=N", "AT+85=T"):
        # "Get EEP INF:" followed by 6 bytes as ASCII hex: [flag96:1][sep:1][id1:2][id2:2]
        if parsed and len(parsed) >= 6:
            flag96 = parsed[0]
            sep = parsed[1]
            id1 = int.from_bytes(parsed[2:4], "big")
            id2 = int.from_bytes(parsed[4:6], "big")
            off = 32 if cmd.endswith("N") else 39
            print(
                f"    DECODED : EEPROM[96]=0x{flag96:02x}  sep=0x{sep:02x}  "
                f"EEPROM[{off}]={id1:04x} / {id2:04x}"
            )
    elif cmd == "AT+83":
        # "Get PAIR state:" followed by 1 byte as ASCII hex
        if parsed and len(parsed) >= 1:
            state = parsed[0]
            label = "paired" if state != 0 else "unpaired"
            print(f"    DECODED : PAIR state = 0x{state:02x} ({label})")
    elif parsed:
        print(f"    DECODED : hex={parsed.hex(' ')}")


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Read-only HID AT+ status reader for SP7412 speakers"
    )
    parser.add_argument("--device", help="Explicit hidraw node (e.g., /dev/hidraw4)")
    parser.add_argument("--timeout", type=float, default=0.8, help="Reply timeout per query in seconds")
    parser.add_argument("--dry-run", action="store_true", help="Print query frames without opening device")
    args = parser.parse_args()

    if args.dry_run:
        print("[*] Dry-run mode (no device opened, read-only queries):")
        for cmd, desc in READ_ONLY_QUERIES:
            rep = build_at_report(cmd)
            print(f"  {cmd:8s} ({desc})")
            print(f"    OUT 65B : 00 {rep[:16].hex(' ')} ... (zero-padded to 65 bytes)")
        return 0

    device = args.device or find_jieli_hidraw()
    if not device:
        print("[-] No Jieli 4c4a:4155 Usage Page 0xFF02 hidraw device found.", file=sys.stderr)
        return 1

    print(f"[+] Opening {device} (read-only AT+ queries, timeout={args.timeout:.2f}s)")
    try:
        fd = os.open(device, os.O_RDWR | os.O_NONBLOCK)
    except PermissionError:
        print(f"[!] Permission denied on {device}. Run with sudo.", file=sys.stderr)
        return 2
    except OSError as exc:
        print(f"[!] Failed to open {device}: {exc}", file=sys.stderr)
        return 1

    try:
        for cmd, desc in READ_ONLY_QUERIES:
            report = build_at_report(cmd)
            buf = b"\x00" + report
            print(f"\n[*] Query {cmd} — {desc}")
            written = os.write(fd, buf)
            if written != len(buf):
                print(f"[!] Short write: {written}/{len(buf)} bytes", file=sys.stderr)
                continue
            replies = read_replies(fd, args.timeout)
            if not replies:
                print("    [-] No reply")
            for idx, r in enumerate(replies, 1):
                print(f"  [+] Reply #{idx} ({len(r)} bytes):")
                decode_reply(cmd, r)
    finally:
        os.close(fd)

    return 0


if __name__ == "__main__":
    sys.exit(main())
