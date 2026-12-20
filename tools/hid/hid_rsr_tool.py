#!/usr/bin/env python3
"""Read-only hidraw diagnostic tool for the Jieli RSR HID interface.

Target: USB VID:PID 4c4a:4155, HID Usage Page 0xFF02, 64-byte reports.

Static firmware analysis established the response-frame layout used by the
FL application:

    55 AA, (payload_length + 4), command, payload...

The optional URSRCIS identifier request uses the 17-byte payload recovered
from the FL image.  It is an identifier transaction, NOT a log-dump command.
No validated full internal-log retrieval protocol was found in the firmware.

Without --execute, no hidraw write is performed.  --dry-run inspects frames
without device access; --listen performs a passive read-only capture.  An
actual hidraw write requires both --execute and --ursrcis-send; no factory
reset/channel commands are implemented.
"""

import argparse
import glob
import os
import select
import sys
import time
from typing import Optional, Tuple


TARGET_HID_ID = "00004C4A:00004155"
TARGET_REPORT_PREFIX = b"\x06\x02\xff"
REPORT_SIZE = 64
HIDRAW_REPORT_ID_SIZE = 1

# Recovered from fl_app_dec.bin at offset 0x23ab7.  This is an identifier
# payload, not a log command and not a factory role/reset command.
URSRCIS_PAYLOAD = bytes.fromhex(
    "fe 55 52 53 52 43 49 53 fe cd 74 a6 20 19 08 08 72"
)


def crc16_xmodem(data: bytes) -> int:
    """CRC-16/XMODEM (poly 0x1021, init 0, no final XOR)."""
    crc = 0
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            if crc & 0x8000:
                crc = ((crc << 1) ^ 0x1021) & 0xFFFF
            else:
                crc = (crc << 1) & 0xFFFF
    return crc


def verify_crc_self_test() -> None:
    result = crc16_xmodem(b"123456789")
    if result != 0x31C3:
        raise AssertionError(f"CRC self-test failed: got 0x{result:04X}")


def build_55aa_frame(command: int, payload: bytes) -> bytes:
    """Build the firmware-observed 55 AA frame, padded to 64 bytes."""
    if not 0 <= command <= 0xFF:
        raise ValueError("command must fit in one byte")
    if len(payload) > REPORT_SIZE - 4:
        raise ValueError("payload is too large for a 64-byte report")
    length = len(payload) + 4
    frame = b"\x55\xaa" + bytes((length, command)) + payload
    return frame.ljust(REPORT_SIZE, b"\x00")


def build_ursrcis_identifier_frame() -> bytes:
    """Build the optional, read-only URSRCIS identifier-send report."""
    return build_55aa_frame(0x08, URSRCIS_PAYLOAD)


def parse_55aa_report(data: bytes) -> Optional[Tuple[int, bytes]]:
    """Return (command, payload) for a 55 AA report, if present.

    hidraw may prepend a report ID.  Both the raw report and the report with
    that leading byte removed are tried.  The length byte includes the two
    header bytes, the length byte itself, and the command byte.
    """
    candidates = [data]
    if data and data[0] == 0:
        candidates.append(data[1:])
    for candidate in candidates:
        if len(candidate) < 4 or candidate[:2] != b"\x55\xaa":
            continue
        length = candidate[2]
        if 4 <= length <= min(len(candidate), REPORT_SIZE):
            command = candidate[3]
            payload = candidate[4:length]
            return command, payload
    return None


def format_hex_ascii(data: bytes) -> str:
    hex_part = data.hex(" ")
    ascii_part = "".join(chr(byte) if 32 <= byte < 127 else "." for byte in data)
    return f"{hex_part}\n    ASCII: {ascii_part}"


def find_jieli_hidraw() -> Optional[str]:
    """Find the target hidraw node through sysfs, without opening it."""
    for sys_dir in sorted(glob.glob("/sys/class/hidraw/hidraw*")):
        name = os.path.basename(sys_dir)
        uevent_path = os.path.join(sys_dir, "device", "uevent")
        rdesc_path = os.path.join(sys_dir, "device", "report_descriptor")
        try:
            with open(uevent_path, "r", encoding="utf-8", errors="replace") as handle:
                uevent = handle.read()
            with open(rdesc_path, "rb") as handle:
                rdesc = handle.read()
        except OSError:
            continue
        if TARGET_HID_ID not in uevent.upper():
            continue
        if not rdesc.startswith(TARGET_REPORT_PREFIX):
            continue
        return f"/dev/{name}"
    return None


def read_reports(fd: int, duration: float) -> list[bytes]:
    """Collect currently available reports for a bounded passive read."""
    packets: list[bytes] = []
    deadline = time.monotonic() + max(0.0, duration)
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        readable, _, _ = select.select([fd], [], [], remaining)
        if not readable:
            break
        while True:
            try:
                chunk = os.read(fd, 128)
            except BlockingIOError:
                break
            except OSError as exc:
                print(f"[!] hidraw read failed: {exc}", file=sys.stderr)
                return packets
            if not chunk:
                break
            packets.append(chunk)
    return packets


def print_report(label: str, report: bytes) -> None:
    parsed = parse_55aa_report(report)
    print(f"[*] {label} ({len(report)} bytes)")
    print(format_hex_ascii(report))
    if parsed is not None:
        command, payload = parsed
        printable = "".join(chr(byte) if 32 <= byte < 127 else "." for byte in payload)
        print(f"    decoded 55 AA frame: command=0x{command:02x}, payload_len={len(payload)}")
        print(f"    payload ASCII: {printable}")
    else:
        print("    no valid 55 AA frame at the report boundary")


def dry_run() -> int:
    verify_crc_self_test()
    print("[+] CRC-16/XMODEM self-test passed (0x31C3)")
    print("[*] Dry-run: no hidraw device was opened and no report was written")
    report = build_ursrcis_identifier_frame()
    print_report("URSRCIS identifier-send report (add 0x00 report ID for hidraw)", report)
    print("[+] A hidraw write would be 65 bytes: 0x00 + the 64-byte report")
    print("[!] No full internal-log dump command is implemented: none was validated")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Read-only Jieli RSR hidraw diagnostic and 55 AA report decoder"
    )
    parser.add_argument("--device", help="Explicit hidraw path (for example /dev/hidraw4)")
    parser.add_argument("--list", action="store_true", help="List target hidraw devices and exit")
    parser.add_argument("--dry-run", action="store_true", help="Print frames without device access")
    parser.add_argument(
        "--execute",
        action="store_true",
        help="Allow an actual hidraw write; required together with --ursrcis-send",
    )
    parser.add_argument(
        "--ursrcis-send",
        action="store_true",
        help="Send the optional read-only URSRCIS identifier-send report",
    )
    parser.add_argument(
        "--listen",
        type=float,
        default=1.0,
        help="Passive hidraw read duration in seconds (default: 1.0)",
    )
    parser.add_argument(
        "--timeout",
        type=float,
        default=0.3,
        help="Response read duration after an identifier-send (default: 0.3)",
    )
    args = parser.parse_args()

    verify_crc_self_test()
    if args.dry_run:
        return dry_run()

    device = args.device or find_jieli_hidraw()
    if args.list:
        if device:
            print(f"[+] Target hidraw device: {device}")
        else:
            print("[-] No Jieli 4c4a:4155 hidraw device with Usage Page 0xFF02 found")
            return 1
        return 0
    if not device:
        print("[-] No target hidraw device found; use --dry-run to inspect frames", file=sys.stderr)
        return 1

    if args.ursrcis_send and not args.execute:
        print("[!] Refusing to write without --execute", file=sys.stderr)
        return 2

    flags = os.O_RDWR if args.ursrcis_send else os.O_RDONLY
    try:
        fd = os.open(device, flags | os.O_NONBLOCK)
    except PermissionError:
        print(f"[!] Permission denied opening {device}; run with appropriate hidraw permissions", file=sys.stderr)
        return 2
    except OSError as exc:
        print(f"[!] Could not open {device}: {exc}", file=sys.stderr)
        return 1

    try:
        if args.listen > 0:
            print(f"[*] Passively reading {device} for {args.listen:.2f}s")
            for index, packet in enumerate(read_reports(fd, args.listen), 1):
                print_report(f"passive report #{index}", packet)

        if args.ursrcis_send:
            report = build_ursrcis_identifier_frame()
            hidraw_buf = b"\x00" + report
            print("[*] Sending optional URSRCIS identifier-send report")
            written = os.write(fd, hidraw_buf)
            if written != len(hidraw_buf):
                print(f"[!] Short write: {written}/{len(hidraw_buf)} bytes", file=sys.stderr)
                return 1
            print(f"[+] Wrote {written} bytes (0x00 report ID + 64-byte report)")
            if args.timeout > 0:
                for index, packet in enumerate(read_reports(fd, args.timeout), 1):
                    print_report(f"response report #{index}", packet)
    finally:
        os.close(fd)

    print("[!] Identifier transaction only; this is not a validated internal-log dump")
    return 0


if __name__ == "__main__":
    sys.exit(main())
