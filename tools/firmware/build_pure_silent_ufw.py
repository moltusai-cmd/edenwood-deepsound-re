#!/usr/bin/env python3
"""Build a pure single-slot Jieli UFW for SP7412 satellites (no RSR_MULTI_PACKAGE).

Validated on all 4 Edenwood Deep Sound (SP7412) satellites (FL, FR, SL, SR).

Why pure single-slot (file_len == imgsize, NO RSR_MULTI_PACKAGE trailer)?
  In SP7412 v1.27, when file_len == imgsize, the firmware enters the
  UPG_FILE_CHECK_ORIGINAL_UFW branch and runs ONLY the JL701N self-upgrade.
  It completely bypasses the multi-package / BK58_RX (BR30) updater, avoiding
  the bug in the obsolete v1 RSR_MULTI_PACKAGE prototype.

Safety:
  NEVER flash this UFW on the subwoofer (different amplifier: TAS5548).
"""

import argparse
import hashlib
import struct
import sys
from pathlib import Path

FLASH1_SIZE = 0x0B2000   # 4 KiB-aligned: covers 0x000000..0x0b1fff of sp7412rx_silent.bin
FLASH2_SIZE = 0x0B1200   # 256 B-aligned: covers 0x000000..0x0b118a (padded with 0xFF)
BANK_DATA_START = 0x1020
APP_AREA_LEN = 0x06B96C
EXPECTED_BANK_LEN = 0x0B016A
RMP_MAGIC = bytes.fromhex("fecd74a620190808")


def jl_crc16(data: bytes) -> int:
    """Jieli CRC-16/XMODEM (poly 0x1021, init 0x0000)."""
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


def jl_sfc_dec(data: bytes, key: int = 0xFFFF, base_offset: int = 0, blocksize: int = 32) -> bytes:
    """Symmetric Jieli SFC block cipher (32-byte blocks)."""
    out = bytearray(data)
    for i in range(0, len(out), blocksize):
        k = (key ^ ((i + base_offset) >> 2)) & 0xFFFF
        for j in range(min(blocksize, len(out) - i)):
            out[i + j] ^= k & 0xFF
            k = ((k << 1) ^ (0x1021 if (k & 0x8000) else 0)) & 0xFFFF
    return bytes(out)


def recompute_bank_header(flash_buf: bytearray) -> None:
    """Recalculate and encrypt the 32-byte bank header at offset 0x1000."""
    old_hdr = jl_enc(bytes(flash_buf[0x1000:0x1020]), 0xFFFF)
    _, _, _, bank_len = struct.unpack_from("<HHII", old_hdr, 0)
    if bank_len != EXPECTED_BANK_LEN:
        raise ValueError(f"Unexpected bank_len at 0x1000: {bank_len:#x} != {EXPECTED_BANK_LEN:#x}")

    region_raw = bytes(flash_buf[BANK_DATA_START : BANK_DATA_START + bank_len])
    region_dec = jl_sfc_dec(region_raw, 0xFFFF, 0)
    hdr_plain = bytearray(
        struct.pack("<HHII", 0, jl_crc16(region_dec), jl_crc16(region_raw), bank_len) + b"\xFF" * 20
    )
    struct.pack_into("<H", hdr_plain, 0, jl_crc16(bytes(hdr_plain[2:])))
    flash_buf[0x1000:0x1020] = jl_enc(bytes(hdr_plain), 0xFFFF)


def parse_template_ufw(raw: bytes):
    """Parse entries from a reference JL701N UFW (e.g. Loewe we412rx.ufw)."""
    hdr = jl_enc(raw[:0x40], 0xFFFF)
    hdrcrc, listcrc, imgsize, numents, ver, align = struct.unpack_from("<HHIHHH", hdr, 0)
    assert jl_crc16(hdr[2:]) == hdrcrc, "Template hdrcrc mismatch"

    entries = []
    elist_enc = raw[0x40 : 0x40 + numents * 0x50]
    for i in range(numents):
        ent = jl_enc(raw[0x40 + i * 0x50 : 0x40 + (i + 1) * 0x50], 0xFFFF)
        etype, eidx, ecrc, res, off, sz, asz = struct.unpack_from("<HHHHIII", ent, 0)
        name = ent[0x40:0x50].split(b"\x00", 1)[0].decode("ascii", "replace")
        entries.append(
            {
                "name": name,
                "ent_plain": bytearray(ent),
                "etype": etype,
                "eidx": eidx,
                "ecrc": ecrc,
                "res": res,
                "off": off,
                "sz": sz,
                "asz": asz,
                "data": raw[off : off + sz],
                "padded": raw[off : off + asz],
            }
        )
    assert jl_crc16(elist_enc) == listcrc, "Template listcrc mismatch"
    return bytearray(hdr), entries


def build_flash1(silent_bin: bytes) -> bytes:
    """Build flash.bin (Bank A) from sp7412rx_silent.bin."""
    flash1 = bytearray(silent_bin[:FLASH1_SIZE])
    recompute_bank_header(flash1)
    return bytes(flash1)


def build_flash2(silent_bin: bytes, template_flash2: bytes) -> bytes:
    """Build flash2.bin (Bank B) with template root dir + BTIF moved to 0x1fef00."""
    flash2 = bytearray(b"\xFF" * FLASH2_SIZE)
    flash2[0x0000:0x1000] = template_flash2[0x0000:0x1000]
    flash2[0x1000:0xB118A] = silent_bin[0x1000:0xB118A]

    app_area_dec = bytearray(
        jl_sfc_dec(bytes(flash2[BANK_DATA_START : BANK_DATA_START + APP_AREA_LEN]), 0xFFFF, 0)
    )
    _, _, _, ah_len = struct.unpack_from("<HHII", app_area_dec, 0x00)
    assert ah_len == APP_AREA_LEN, f"Unexpected app_area_head len={ah_len:#x}"

    btif_rec = bytearray(app_area_dec[0x80:0xA0])
    assert btif_rec[16:32].split(b"\x00", 1)[0] == b"BTIF"
    assert struct.unpack_from("<I", btif_rec, 4)[0] == 0x1FE000
    struct.pack_into("<I", btif_rec, 4, 0x1FEF00)
    struct.pack_into("<H", btif_rec, 0, jl_crc16(bytes(btif_rec[2:])))
    app_area_dec[0x80:0xA0] = btif_rec

    struct.pack_into("<H", app_area_dec, 2, jl_crc16(bytes(app_area_dec[0x20:APP_AREA_LEN])))
    struct.pack_into("<H", app_area_dec, 0, jl_crc16(bytes(app_area_dec[2:0x20])))

    flash2[BANK_DATA_START : BANK_DATA_START + 0xA0] = jl_sfc_dec(
        bytes(app_area_dec[:0xA0]), 0xFFFF, 0
    )
    recompute_bank_header(flash2)
    return bytes(flash2)


def verify_pure_ufw(ufw_bytes: bytes, expected_flash1: bytes, expected_flash2: bytes) -> None:
    """Re-parse the generated UFW and verify all CRCs and single-slot invariants."""
    assert RMP_MAGIC not in ufw_bytes, "RSR_MULTI_PACKAGE magic must NOT be present!"

    hdr = jl_enc(ufw_bytes[:0x40], 0xFFFF)
    hdrcrc, listcrc, imgsize, numents, ver, align = struct.unpack_from("<HHIHHH", hdr, 0)
    chip = hdr[0x10:0x20].split(b"\x00", 1)[0].decode("ascii", "replace")
    assert chip == "JL701N", f"Unexpected chip: {chip}"
    assert numents == 10 and ver == 4 and align == 512
    assert imgsize == len(ufw_bytes), f"imgsize ({imgsize}) != file_len ({len(ufw_bytes)})"
    assert jl_crc16(hdr[2:]) == hdrcrc, "UFW hdrcrc mismatch"

    elist_enc = ufw_bytes[0x40 : 0x40 + numents * 0x50]
    assert jl_crc16(elist_enc) == listcrc, "UFW listcrc mismatch"

    parsed = {}
    for i in range(numents):
        ent = jl_enc(ufw_bytes[0x40 + i * 0x50 : 0x40 + (i + 1) * 0x50], 0xFFFF)
        _, _, ecrc, _, off, sz, _ = struct.unpack_from("<HHHHIII", ent, 0)
        name = ent[0x40:0x50].split(b"\x00", 1)[0].decode("ascii", "replace")
        blob = ufw_bytes[off : off + sz]
        if name in ("info.log", "ota.bin", "flash.bin", "flash2.bin", "tail.bin"):
            assert jl_crc16(blob) == ecrc, f"CRC mismatch for {name}"
        parsed[name] = blob

    assert parsed["flash.bin"] == expected_flash1
    assert parsed["flash2.bin"] == expected_flash2

    for label, fb in (("flash.bin", parsed["flash.bin"]), ("flash2.bin", parsed["flash2.bin"])):
        assert fb[0x04:0x08] == b"0.01", f"{label}: bad VID"
        assert fb[0x10:0x1C] == b"AC701N_RSR_T", f"{label}: bad PID"
        bh = jl_enc(fb[0x1000:0x1020], 0xFFFF)
        bh_hc, bh_dc, bh_rc, bh_len = struct.unpack_from("<HHII", bh, 0)
        assert jl_crc16(bh[2:]) == bh_hc and bh_len == EXPECTED_BANK_LEN
        raw_region = fb[BANK_DATA_START : BANK_DATA_START + bh_len]
        dec_region = jl_sfc_dec(raw_region, 0xFFFF, 0)
        assert jl_crc16(raw_region) == bh_rc and jl_crc16(dec_region) == bh_dc

        ah_hc, ah_dc, _, ah_len = struct.unpack_from("<HHII", dec_region, 0)
        assert jl_crc16(dec_region[2:0x20]) == ah_hc
        assert jl_crc16(dec_region[0x20:ah_len]) == ah_dc

        tone_ent = dec_region[ah_len : ah_len + 0x20]
        t_hc, t_dc, t_addr, t_len = struct.unpack_from("<HHII", tone_ent, 0)
        assert tone_ent[16:32].split(b"\x00", 1)[0] == b"tone"
        assert jl_crc16(tone_ent[2:]) == t_hc
        assert jl_crc16(dec_region[ah_len + t_addr : ah_len + t_len]) == t_dc

        found_fl = False
        for pos in range(ah_len, ah_len + 0x1000, 32):
            rec = dec_region[pos : pos + 32]
            if all(b in (0, 0xFF) for b in rec):
                break
            hc, dc, ad, ln = struct.unpack_from("<HHII", rec, 0)
            if rec[16:32].split(b"\x00", 1)[0] == b"fl_edw.mp3":
                assert ln == 344 and dc == 0x6C30 and hc == 0xE0B6
                assert jl_crc16(rec[2:]) == hc
                assert jl_crc16(dec_region[ah_len + ad : ah_len + ad + ln]) == dc
                found_fl = True
                break
        assert found_fl, f"{label}: fl_edw.mp3 not found"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--silent-bin",
        type=Path,
        required=True,
        help="Patched 2 MiB sp7412rx_silent.bin produced by patch_fl_edw.py",
    )
    parser.add_argument(
        "--template-ufw",
        type=Path,
        required=True,
        help="Reference JL701N UFW (e.g. Loewe we412rx.ufw) for boot/ota/isd metadata",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=Path("sp7412r_pure_silent.ufw"),
        help="Output UFW file path (rename to sp7412r.ufw on FAT32 USB stick)",
    )
    args = parser.parse_args()

    silent_bin = args.silent_bin.read_bytes()
    assert len(silent_bin) == 0x200000, f"Expected 2 MiB image, got {len(silent_bin)}"

    hdr_plain, entries = parse_template_ufw(args.template_ufw.read_bytes())
    tmpl_flash2 = next(e["data"] for e in entries if e["name"] == "flash2.bin")

    flash1 = build_flash1(silent_bin)
    flash2 = build_flash2(silent_bin, tmpl_flash2)

    cursor = 0x40 + len(entries) * 0x50
    elist_enc = bytearray()
    payload = bytearray()

    for e in entries:
        name = e["name"]
        ent = bytearray(e["ent_plain"])
        if name == "flash.bin":
            blob = flash1
            padded = flash1
            struct.pack_into("<H", ent, 4, jl_crc16(blob))
        elif name == "flash2.bin":
            blob = flash2
            padded = flash2
            struct.pack_into("<H", ent, 4, jl_crc16(blob))
        else:
            blob = e["data"]
            padded = e["padded"]

        assert len(padded) % 0x20 == 0
        struct.pack_into("<III", ent, 8, cursor, len(blob), len(padded))
        elist_enc.extend(jl_enc(bytes(ent), 0xFFFF))
        payload.extend(padded)
        cursor += len(padded)

    struct.pack_into("<HI", hdr_plain, 2, jl_crc16(bytes(elist_enc)), cursor)
    struct.pack_into("<H", hdr_plain, 0, jl_crc16(bytes(hdr_plain[2:])))

    ufw_bytes = jl_enc(bytes(hdr_plain), 0xFFFF) + bytes(elist_enc) + bytes(payload)
    verify_pure_ufw(ufw_bytes, flash1, flash2)

    args.output.write_bytes(ufw_bytes)
    sha = hashlib.sha256(ufw_bytes).hexdigest()
    print(f"[+] Wrote pure single-slot UFW: {args.output} ({len(ufw_bytes)} B, SHA-256={sha})")
    print("[+] Verified: imgsize == file_len, RSR_MULTI_PACKAGE absent, all CRCs OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
