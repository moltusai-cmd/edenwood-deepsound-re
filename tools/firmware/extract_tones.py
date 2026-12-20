#!/usr/bin/env python3
"""Extract tone resources from either a Jieli UFW image or a raw 2 MiB flash dump."""

import argparse
import struct
import sys
from pathlib import Path

APP_DIR_BASE = 0x001020


def jl_enc(data: bytes, key: int = 0xFFFF) -> bytes:
    """Apply Jieli ENC XOR cipher (symmetric)."""
    out = bytearray(data)
    for i in range(len(out)):
        out[i] ^= key & 0xFF
        key = ((key << 1) ^ (0x1021 if (key & 0x8000) else 0)) & 0xFFFF
    return bytes(out)


def jl_crc16(data: bytes, crc: int = 0) -> int:
    """Compute Jieli CRC-16/XMODEM (poly 0x1021, init 0x0000)."""
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if (crc & 0x8000) else (crc << 1) & 0xFFFF
    return crc


def jl_sfc_dec(data: bytes, key: int = 0xFFFF, base_offset: int = 0, blocksize: int = 32) -> bytes:
    """Decrypt Jieli SFC-scrambled region in 32-byte blocks."""
    out = bytearray(data)
    for i in range(0, len(out), blocksize):
        k = (key ^ ((i + base_offset) >> 2)) & 0xFFFF
        for j in range(min(blocksize, len(out) - i)):
            out[i + j] ^= k & 0xFF
            k = ((k << 1) ^ (0x1021 if (k & 0x8000) else 0)) & 0xFFFF
    return bytes(out)


def load_flash_bin(input_path: Path) -> bytes:
    """Return flash.bin bytes from either a .ufw package or a raw flash dump."""
    raw = input_path.read_bytes()
    if input_path.suffix.lower() != ".ufw":
        return raw

    hdr = jl_enc(raw[:0x40])
    _, _, _, numents, _, _ = struct.unpack_from("<HHIHHH", hdr, 0)
    for i in range(numents):
        ent = jl_enc(raw[0x40 + i * 0x50 : 0x40 + (i + 1) * 0x50])
        _, _, _, _, off, sz, _ = struct.unpack_from("<HHHHIII", ent, 0)
        name = ent[0x40:0x50].split(b"\x00", 1)[0].decode("ascii", "replace")
        if name == "flash.bin":
            return raw[off : off + sz]

    raise ValueError(f"flash.bin entry not found in UFW: {input_path}")


def extract_tones(input_path: Path, out_dir: Path, only_mp3: bool = False) -> int:
    """Parse flash.bin -> app_area_head -> tone SDFILE and extract entries."""
    flash_bin = load_flash_bin(input_path)
    dec = jl_sfc_dec(flash_bin[APP_DIR_BASE:], key=0xFFFF, base_offset=0)
    _, _, _, app_area_len = struct.unpack_from("<HHII", dec, 0)
    head_name = dec[16:32].split(b"\x00", 1)[0].decode("ascii", "replace")
    print(f"[+] Decrypted flash[0x{APP_DIR_BASE:x}:]: {head_name!r} len=0x{app_area_len:x}")

    tone_base = app_area_len
    out_dir.mkdir(parents=True, exist_ok=True)

    extracted = 0
    for pos in range(tone_base, min(tone_base + 0x1000, len(dec)), 32):
        entry = dec[pos : pos + 32]
        if all(b in (0x00, 0xFF) for b in entry):
            break
        _, dcrc, eaddr, elen = struct.unpack_from("<HHII", entry, 0)
        ename = entry[16:32].split(b"\x00", 1)[0].decode("ascii", "replace")
        if not ename or not all(32 <= ord(c) < 127 for c in ename):
            break

        if pos == tone_base and ename == "tone":
            print(f"[+] Tone directory header: addr=0x{eaddr:x} total_len=0x{elen:x} ({elen} B)")
            continue

        if only_mp3 and not ename.lower().endswith(".mp3"):
            continue

        file_start = tone_base + eaddr
        file_end = file_start + elen
        if file_end > len(dec):
            print(f"[!] Entry {ename!r} exceeds image bounds", file=sys.stderr)
            return 1

        payload = dec[file_start:file_end]
        calc_dcrc = jl_crc16(payload)
        if calc_dcrc != dcrc:
            print(f"[!] CRC mismatch for {ename!r}: calc=0x{calc_dcrc:04x} != 0x{dcrc:04x}", file=sys.stderr)
            return 1

        hdr4 = payload[:4]
        if ename.lower().endswith(".mp3"):
            is_id3 = hdr4[:3] == b"ID3"
            is_sync = len(hdr4) >= 2 and hdr4[0] == 0xFF and (hdr4[1] & 0xE0) == 0xE0
            if not (is_id3 or is_sync):
                print(f"[!] Invalid MP3 header in {ename}: {hdr4.hex(' ')}", file=sys.stderr)
                return 1

        out_path = out_dir / ename
        out_path.write_bytes(payload)
        print(f"    {ename:16s}  {elen:7d} B  dcrc=0x{dcrc:04x}  hdr={hdr4.hex(' ')}")
        extracted += 1

    print(f"[+] Extracted {extracted} file(s) to {out_dir}")
    return 0 if extracted > 0 else 1


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("input", type=Path, help="Path to a .ufw package or raw 2 MiB flash dump")
    parser.add_argument("output_dir", type=Path, help="Directory to write extracted tone files")
    parser.add_argument("--mp3-only", action="store_true", help="Extract only .mp3 files")
    args = parser.parse_args()
    return extract_tones(args.input, args.output_dir, only_mp3=args.mp3_only)


if __name__ == "__main__":
    sys.exit(main())
