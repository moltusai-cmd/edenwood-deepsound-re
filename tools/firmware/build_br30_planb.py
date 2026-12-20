#!/usr/bin/env python3
"""Rebuild the 8 KiB BR30 (WS201_MOD_V03) Plan B boot image.

Reconstructs flash offsets 0x0000..0x1fff ONLY, keeping the intact
Edenwood Wls_Version=12 application at 0x02000..0x7ffff untouched:
  - Preserves flash_head (0x00..0x1f), app_dir_head (0x60..0x7f),
    and key_mac (0x80..0x9f) verbatim from the broken 512 KiB BR30 dump.
  - Embeds an official Jieli BR30 LRC bootloader (uboot_lrc.boot) at 0x00a0,
    encrypted as jl_enc(plain[:16], 0xFFFF) + jl_enc(plain[16:], 0xFFFF).
  - Appends a raw unencrypted isd_config.ini (SPI=2_3_0_0, PLL_SRC=LRC)
    immediately after uboot.boot.
"""

import argparse
import hashlib
import struct
import sys
from pathlib import Path

EXPECTED_PLANB_LEN = 0x2000
UBOOT_FLASH_OFF = 0x00A0
# Standard JieLi BR30 isd_config.ini 32-byte header prefix
ISD_CONFIG_PREFIX = bytes.fromhex(
    "203413d65997fa2e6f41768928f01eb81c4bb54aa815520a5af99457570b2e22"
)


def jl_crc16(data: bytes) -> int:
    """Compute Jieli CRC-16/XMODEM (poly 0x1021, init 0x0000)."""
    crc = 0
    for b in data:
        crc ^= b << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x1021) & 0xFFFF if (crc & 0x8000) else (crc << 1) & 0xFFFF
    return crc


def jl_enc(data: bytes, key: int = 0xFFFF) -> bytes:
    """Symmetric Jieli LFSR XOR cipher (poly 0x1021)."""
    out = bytearray(data)
    k = key
    for i in range(len(out)):
        out[i] ^= k & 0xFF
        k = ((k << 1) ^ (0x1021 if (k & 0x8000) else 0)) & 0xFFFF
    return bytes(out)


def build_isd_config_ini() -> bytes:
    """Build raw unencrypted isd_config.ini TLV blob (SPI=2_3_0_0, PLL_SRC=LRC)."""
    tlvs = bytearray()
    for key, val in (("SPI", "2_3_0_0"), ("PLL_SRC", "LRC")):
        kb = key.encode("ascii") + b"\x00"
        vb = val.encode("ascii")
        tlvs.append(len(vb))
        tlvs.extend(kb)
        tlvs.extend(vb)
    crc = jl_crc16(ISD_CONFIG_PREFIX)
    return ISD_CONFIG_PREFIX + struct.pack("<H", crc) + bytes(tlvs)


def make_root_entry(dcrc: int, addr: int, length: int, attr: int, res: int, name: bytes) -> bytes:
    """Encode a 32-byte BR30 JLFS root directory entry encrypted with key 0xFFFF."""
    name_field = name.ljust(16, b"\x00")[:16]
    inner = struct.pack("<HIIBB16s", dcrc, addr, length, attr, res, name_field) + b"\x00\x00"
    hcrc = jl_crc16(inner)
    plain = struct.pack("<H", hcrc) + inner
    assert len(plain) == 32
    return jl_enc(plain, 0xFFFF)


def verify_planb_8k(img: bytes, uboot_plain: bytes, isd_raw: bytes) -> None:
    """Re-parse the generated 8 KiB boot sector and verify all CRCs."""
    assert len(img) == EXPECTED_PLANB_LEN

    ub_ent = jl_enc(img[0x20:0x40], 0xFFFF)
    ub_hc, ub_dc, ub_addr, ub_len, ub_attr, ub_res = struct.unpack_from("<HHIIBB", ub_ent, 0)
    assert ub_hc == jl_crc16(ub_ent[2:])
    assert ub_addr == UBOOT_FLASH_OFF and ub_len == len(uboot_plain)
    assert ub_attr == 0x40 and ub_res == 0x00
    ub_dec = jl_enc(img[ub_addr : ub_addr + 16], 0xFFFF) + jl_enc(
        img[ub_addr + 16 : ub_addr + ub_len], 0xFFFF
    )
    assert ub_dec == uboot_plain
    assert jl_crc16(ub_dec) == ub_dc

    isd_ent = jl_enc(img[0x40:0x60], 0xFFFF)
    isd_hc, isd_dc, isd_addr, isd_len, isd_attr, isd_res = struct.unpack_from("<HHIIBB", isd_ent, 0)
    assert isd_hc == jl_crc16(isd_ent[2:])
    assert isd_addr == ub_addr + ub_len and isd_len == len(isd_raw)
    assert isd_attr == 0x02 and isd_res == 0xFF
    assert img[isd_addr : isd_addr + isd_len] == isd_raw
    assert jl_crc16(img[isd_addr : isd_addr + isd_len]) == isd_dc

    assert all(b == 0xFF for b in img[isd_addr + isd_len :])


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--broken-dump",
        type=Path,
        required=True,
        help="Path to 512 KiB BR30 dump (keeps flash_head, app_dir_head, key_mac entries)",
    )
    parser.add_argument(
        "--uboot-lrc",
        type=Path,
        required=True,
        help="Path to official BR30 uboot_lrc.boot (from Jieli-Tech/fw-AC63_BT_SDK)",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=Path("fl_br30_planb_8k.bin"),
        help="Output 8 KiB boot image path (default: ./fl_br30_planb_8k.bin)",
    )
    args = parser.parse_args()

    broken = args.broken_dump.read_bytes()
    assert len(broken) >= EXPECTED_PLANB_LEN, "Broken dump must be at least 8 KiB"

    uboot_plain = args.uboot_lrc.read_bytes()
    isd_raw = build_isd_config_ini()
    isd_addr = UBOOT_FLASH_OFF + len(uboot_plain)
    assert isd_addr + len(isd_raw) <= EXPECTED_PLANB_LEN, "Bootloader + isd_config.ini exceed 8 KiB"

    img = bytearray(b"\xFF" * EXPECTED_PLANB_LEN)
    # Keep original flash_head (0x00..0x1f), app_dir_head (0x60..0x7f), key_mac (0x80..0x9f)
    img[0x00:0x20] = broken[0x00:0x20]
    img[0x60:0xA0] = broken[0x60:0xA0]

    # Write root directory entries for uboot.boot and isd_config.ini
    img[0x20:0x40] = make_root_entry(
        jl_crc16(uboot_plain), UBOOT_FLASH_OFF, len(uboot_plain), 0x40, 0x00, b"\x00\x00uboot.boot"
    )
    img[0x40:0x60] = make_root_entry(
        jl_crc16(isd_raw), isd_addr, len(isd_raw), 0x02, 0xFF, b"\x00\x00isd_config.ini"
    )

    # Encrypt uboot.boot as header(16B) + payload(rest), each separately with key 0xFFFF
    img[UBOOT_FLASH_OFF : UBOOT_FLASH_OFF + len(uboot_plain)] = (
        jl_enc(uboot_plain[:16], 0xFFFF) + jl_enc(uboot_plain[16:], 0xFFFF)
    )
    # Write raw unencrypted isd_config.ini
    img[isd_addr : isd_addr + len(isd_raw)] = isd_raw

    verify_planb_8k(bytes(img), uboot_plain, isd_raw)
    args.output.write_bytes(bytes(img))
    sha = hashlib.sha256(bytes(img)).hexdigest()
    print(f"[+] Wrote {args.output} ({len(img)} B, SHA-256={sha})")
    print(
        f"[+] uboot.boot @ 0x{UBOOT_FLASH_OFF:04x} ({len(uboot_plain)} B, dc=0x{jl_crc16(uboot_plain):04x})"
    )
    print(
        f"[+] isd_config.ini @ 0x{isd_addr:04x} ({len(isd_raw)} B, dc=0x{jl_crc16(isd_raw):04x}, "
        "SPI=2_3_0_0, PLL_SRC=LRC)"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
