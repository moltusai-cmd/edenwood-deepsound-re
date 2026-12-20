#!/usr/bin/env python3
"""Surgically replace fl_edw.mp3 with silence in a 2 MiB SP7412 RX flash dump.

Outputs:
  - <out-dir>/fl_edw_silent.mp3
  - <out-dir>/sp7412rx_silent.bin
  - <out-dir>/patch_06c000.bin (4 KiB)
  - <out-dir>/patch_0ad000.bin (8 KiB)
  - <out-dir>/stock_06c000.bin (4 KiB backup)
  - <out-dir>/stock_0ad000.bin (8 KiB backup)
"""

import argparse
import hashlib
import struct
import sys
from pathlib import Path

EXPECTED_DUMP_SHA256 = "8da0d556e4658e33b91f45448981b76410ccdd67615b2a89a06b311a7b01d0bb"

APP_DIR_BASE = 0x001020
APP_DIR_LEN = 0x0F7000  # 0x001020 .. 0x0f8020

TONE_DEC_OFF = 0x06B96C         # flash 0x06c98c
FL_EDW_HDR_DEC_OFF = 0x06BF4C   # flash 0x06cf6c
FL_EDW_DATA_DEC_OFF = 0x0AC2AC  # flash 0x0ad2cc
FL_EDW_ORIG_LEN = 4452          # 0x1164 -> ends at flash 0x0ae430
TONE_TOTAL_LEN = 268976


def jl_crc16(data: bytes, crc: int = 0) -> int:
    """Compute Jieli CRC-16/XMODEM (poly 0x1021, init 0x0000)."""
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if (crc & 0x8000) else (crc << 1) & 0xFFFF
    return crc


def jl_sfc_crypt(data: bytes, key: int = 0xFFFF, base_offset: int = 0, blocksize: int = 32) -> bytes:
    """Symmetric Jieli SFC cipher in 32-byte blocks."""
    out = bytearray(data)
    for i in range(0, len(out), blocksize):
        k = (key ^ ((i + base_offset) >> 2)) & 0xFFFF
        for j in range(min(blocksize, len(out) - i)):
            out[i + j] ^= k & 0xFF
            k = ((k << 1) ^ (0x1021 if (k & 0x8000) else 0)) & 0xFFFF
    return bytes(out)


def build_silent_mp3() -> bytes:
    """Build a valid 344-byte silent MPEG v2.5 11.025 kHz 24 kbps JntStereo MP3."""
    id3_hdr = b"ID3\x03\x00\x00\x00\x00\x00\x16" + (b"\x00" * 22)
    assert len(id3_hdr) == 32
    frame = b"\xFF\xE3\x30\x70" + (b"\x00" * 152)
    assert len(frame) == 156
    mp3 = id3_hdr + frame * 2
    assert len(mp3) == 344
    return mp3


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--input",
        type=Path,
        required=True,
        help="Path to stock 2 MiB SP7412 RX flash dump (e.g. sp7412rx_fl_dump1.bin)",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=Path("out_silent"),
        help="Output directory for patched image and 4 KiB sector backups (default: ./out_silent)",
    )
    parser.add_argument(
        "--skip-sha-check",
        action="store_true",
        help="Allow patching a dump with a different VM sector (e.g. FR/SL/SR dumps)",
    )
    args = parser.parse_args()

    orig = args.input.read_bytes()
    assert len(orig) == 0x200000, f"Expected 2 MiB dump, got {len(orig)} bytes"
    sha = hashlib.sha256(orig).hexdigest()
    if not args.skip_sha_check and sha != EXPECTED_DUMP_SHA256:
        print(
            f"[-] SHA-256 {sha} differs from reference FL dump ({EXPECTED_DUMP_SHA256}).\n"
            f"    If this is a stock FR/SL/SR dump (only VM differs), re-run with --skip-sha-check.",
            file=sys.stderr,
        )
        return 1
    print(f"[+] Input dump SHA-256: {sha}")

    dec = bytearray(jl_sfc_crypt(orig[APP_DIR_BASE : APP_DIR_BASE + APP_DIR_LEN]))

    # Verify original tone header
    t_hcrc, t_dcrc, _, t_len = struct.unpack_from("<HHII", dec, TONE_DEC_OFF)
    t_name = dec[TONE_DEC_OFF + 16 : TONE_DEC_OFF + 32].split(b"\x00", 1)[0].decode("ascii")
    assert t_name == "tone", f"Unexpected tone name: {t_name!r}"
    assert t_len == TONE_TOTAL_LEN, f"Unexpected tone len: {t_len}"
    assert t_hcrc == 0x857C and t_dcrc == 0x70E6, f"Unexpected tone CRCs: {t_hcrc:04x}/{t_dcrc:04x}"

    # Verify original fl_edw.mp3 entry
    f_hcrc, f_dcrc, f_addr, f_len = struct.unpack_from("<HHII", dec, FL_EDW_HDR_DEC_OFF)
    f_name = dec[FL_EDW_HDR_DEC_OFF + 16 : FL_EDW_HDR_DEC_OFF + 32].split(b"\x00", 1)[0].decode("ascii")
    assert f_name == "fl_edw.mp3", f"Unexpected entry name: {f_name!r}"
    assert TONE_DEC_OFF + f_addr == FL_EDW_DATA_DEC_OFF, f"Unexpected offset: {f_addr:#x}"
    assert f_len == FL_EDW_ORIG_LEN, f"Unexpected fl_edw len: {f_len}"
    assert f_hcrc == 0x0637 and f_dcrc == 0x5104, f"Unexpected fl_edw CRCs: {f_hcrc:04x}/{f_dcrc:04x}"

    args.output_dir.mkdir(parents=True, exist_ok=True)
    silent_mp3 = build_silent_mp3()
    (args.output_dir / "fl_edw_silent.mp3").write_bytes(silent_mp3)
    print(f"[+] Built fl_edw_silent.mp3 ({len(silent_mp3)} B, crc=0x{jl_crc16(silent_mp3):04x})")

    # Patch fl_edw.mp3 payload and zero the remainder of its original slot
    dec[FL_EDW_DATA_DEC_OFF : FL_EDW_DATA_DEC_OFF + len(silent_mp3)] = silent_mp3
    dec[FL_EDW_DATA_DEC_OFF + len(silent_mp3) : FL_EDW_DATA_DEC_OFF + FL_EDW_ORIG_LEN] = (
        b"\x00" * (FL_EDW_ORIG_LEN - len(silent_mp3))
    )

    # Update fl_edw.mp3 directory entry
    new_f_dcrc = jl_crc16(silent_mp3)
    struct.pack_into("<H", dec, FL_EDW_HDR_DEC_OFF + 2, new_f_dcrc)
    struct.pack_into("<I", dec, FL_EDW_HDR_DEC_OFF + 8, len(silent_mp3))
    new_f_hcrc = jl_crc16(bytes(dec[FL_EDW_HDR_DEC_OFF + 2 : FL_EDW_HDR_DEC_OFF + 32]))
    struct.pack_into("<H", dec, FL_EDW_HDR_DEC_OFF, new_f_hcrc)

    # Update tone directory header
    new_t_dcrc = jl_crc16(bytes(dec[TONE_DEC_OFF + 0x20 : TONE_DEC_OFF + TONE_TOTAL_LEN]))
    struct.pack_into("<H", dec, TONE_DEC_OFF + 2, new_t_dcrc)
    new_t_hcrc = jl_crc16(bytes(dec[TONE_DEC_OFF + 2 : TONE_DEC_OFF + 32]))
    struct.pack_into("<H", dec, TONE_DEC_OFF, new_t_hcrc)

    # Re-encrypt bank and build patched 2 MiB image
    patched = bytearray(orig)
    patched[APP_DIR_BASE : APP_DIR_BASE + APP_DIR_LEN] = jl_sfc_crypt(bytes(dec))
    patched_bytes = bytes(patched)

    # Strict diff isolation check
    allowed_ranges = (
        (0x06C98C, 0x06C9AC),  # tone header
        (0x06CF6C, 0x06CF8C),  # fl_edw.mp3 header
        (0x0AD2CC, 0x0AE430),  # fl_edw.mp3 payload
    )
    changed_offsets = [i for i in range(len(orig)) if orig[i] != patched_bytes[i]]
    assert changed_offsets, "Patch produced no differences!"
    for off in changed_offsets:
        assert any(lo <= off < hi for lo, hi in allowed_ranges), (
            f"Unexpected modification outside allowed ranges at flash 0x{off:06x}"
        )
    print(f"[+] Strict diff isolation passed: {len(changed_offsets)} byte(s) changed in 3 exact ranges")

    # Independent re-decryption and full CRC-16 check
    redec = jl_sfc_crypt(patched_bytes[APP_DIR_BASE : APP_DIR_BASE + APP_DIR_LEN])

    ah_hcrc, ah_dcrc, _, ah_len = struct.unpack_from("<HHII", redec, 0)
    assert ah_hcrc == jl_crc16(redec[2:32]), "app_area_head hcrc mismatch"
    assert ah_dcrc == jl_crc16(redec[0x20:ah_len]), "app_area_head dcrc mismatch"

    for pos in range(TONE_DEC_OFF, TONE_DEC_OFF + 0x600, 32):
        ent = redec[pos : pos + 32]
        if all(b in (0x00, 0xFF) for b in ent):
            break
        hcrc, dcrc, eaddr, elen = struct.unpack_from("<HHII", ent, 0)
        nm = ent[16:32].split(b"\x00", 1)[0].decode("ascii")
        assert hcrc == jl_crc16(ent[2:32]), f"{nm} hcrc mismatch"
        fdata = (
            redec[TONE_DEC_OFF + 0x20 : TONE_DEC_OFF + elen]
            if nm == "tone"
            else redec[TONE_DEC_OFF + eaddr : TONE_DEC_OFF + eaddr + elen]
        )
        assert dcrc == jl_crc16(fdata), f"{nm} dcrc mismatch"

    cfg_off = TONE_DEC_OFF + TONE_TOTAL_LEN
    c_hcrc, c_dcrc, c_addr, c_len = struct.unpack_from("<HHII", redec, cfg_off)
    c_name = redec[cfg_off + 16 : cfg_off + 32].split(b"\x00", 1)[0].decode("ascii")
    assert c_name == "cfg_tool.bin"
    assert c_hcrc == jl_crc16(redec[cfg_off + 2 : cfg_off + 32]), "cfg_tool.bin hcrc mismatch"
    assert c_dcrc == jl_crc16(redec[cfg_off + c_addr : cfg_off + c_len]), "cfg_tool.bin dcrc mismatch"
    print("[+] Full CRC-16 verification passed (app_area_head, all tone entries, cfg_tool.bin)")

    (args.output_dir / "sp7412rx_silent.bin").write_bytes(patched_bytes)
    (args.output_dir / "patch_06c000.bin").write_bytes(patched_bytes[0x06C000:0x06D000])
    (args.output_dir / "patch_0ad000.bin").write_bytes(patched_bytes[0x0AD000:0x0AF000])
    (args.output_dir / "stock_06c000.bin").write_bytes(orig[0x06C000:0x06D000])
    (args.output_dir / "stock_0ad000.bin").write_bytes(orig[0x0AD000:0x0AF000])

    print(
        f"[+] Updated CRCs: tone hcrc=0x{new_t_hcrc:04x} dcrc=0x{new_t_dcrc:04x} | "
        f"fl_edw.mp3 hcrc=0x{new_f_hcrc:04x} dcrc=0x{new_f_dcrc:04x} len={len(silent_mp3)}"
    )
    print(f"[+] Wrote outputs to {args.output_dir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
