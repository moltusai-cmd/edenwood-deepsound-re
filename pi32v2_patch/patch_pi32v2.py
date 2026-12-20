#!/usr/bin/env python3
"""Build a reversible PI32v2 AT+77/AT+7A diagnostic patch.

This script only reads the stock FL dump and writes files below
``pi32v2_patch/output``.  It never flashes a device and never opens a HID
node.  The two assembly sources are assembled and linked with the local
pi32v2-isa checkout, then every branch target and CRC is checked again.

Address mappings used by this firmware image:
  * code XIP:  virtual = 0x6000000 + flash_offset
               app_dec_offset = flash_offset - 0x1020
  * direct data: virtual = 0x6000000 + app_dec_offset

The latter distinction matters: 0x601d882 is a direct-data descriptor,
whereas 0x60078d6 is a code-XIP address.  The stock OTA helper at
0x6003394 loads 0x601d882; the adjacent stock string names that descriptor
WLS_BK58_T1.  No claim of an RX-specific hardware test is made here.

AT+fb and AT+fc already enter the two reused code slots.  Reusing those
slots therefore makes them aliases of the new diagnostics as well; the
stock bodies are intentionally replaced, not preserved.
"""

from __future__ import annotations

import argparse
import hashlib
import struct
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ISA_ROOT = ROOT / "pi32v2-isa"
PATCH_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(ISA_ROOT))

from pi32v2isa import asm, codec, elf, ld, table  # noqa: E402


STOCK_PATH = ROOT / "local_backups" / "dumps" / "dump_origin" / "sp7412rx_fl_dump1.bin"
EXPECTED_STOCK_SHA256 = "8da0d556e4658e33b91f45448981b76410ccdd67615b2a89a06b311a7b01d0bb"
EXPECTED_APP_SHA256 = "70a244e38c15d678871cf094c94dc35c2b55035568f56fa104be9524ffacb5a5"

FLASH_SIZE = 0x200000
APP_FLASH_BASE = 0x001020
APP_AREA_LEN = 0x06B96C
APP_BIN_OFF = 0x100
APP_BIN_LEN = 0x06B86C
BANK_LEN = 0x0B016A
CODE_BASE = 0x6000000
DATA_BASE = 0x6000000

AT_HANDLER = 0x60078D6
TBB_ADDR = 0x6007932
SCAN_ADDR = 0x6007956
SCAN_SLOT_END = 0x60079A2       # 76 bytes available before the old final goto
OTA_ADDR = 0x6007A92
OTA_SLOT_END = 0x6007AB4        # 34 bytes available
HID_SEND_ADDR = 0x6007A2A
I2C_START_ADDR = 0x6001440
I2C_SEND_ADDR = 0x6001534
I2C_STOP_ADDR = 0x6001660
OTA_READ_ADDR = 0x6003394
I2C_DEV_ADDR = 0x601D882        # direct-data address, not code-XIP mapping

STOCK_TBB = bytes.fromhex("0a 7c 39 3c 7c 7c 7c 7c 7c 7c 42 4d 59 65 70 84 90 9d a5")


def crc16(data: bytes) -> int:
    """Jieli CRC-16/XMODEM, polynomial 0x1021, initial value zero."""
    crc = 0
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            if crc & 0x8000:
                crc = ((crc << 1) ^ 0x1021) & 0xFFFF
            else:
                crc = (crc << 1) & 0xFFFF
    return crc


def jl_enc(data: bytes, key: int = 0xFFFF) -> bytes:
    """Symmetric Jieli byte stream cipher used by the bank header."""
    out = bytearray(data)
    k = key
    for i in range(len(out)):
        out[i] ^= k & 0xFF
        k = ((k << 1) ^ (0x1021 if k & 0x8000 else 0)) & 0xFFFF
    return bytes(out)


def sfc(data: bytes, key: int = 0xFFFF, base_offset: int = 0, blocksize: int = 32) -> bytes:
    """Symmetric SFC flash cipher; encryption and decryption are identical."""
    out = bytearray(data)
    for i in range(0, len(out), blocksize):
        k = (key ^ ((i + base_offset) >> 2)) & 0xFFFF
        for j in range(min(blocksize, len(out) - i)):
            out[i + j] ^= k & 0xFF
            k = ((k << 1) ^ (0x1021 if k & 0x8000 else 0)) & 0xFFFF
    return bytes(out)


def code_offset(address: int) -> int:
    """Convert a code-XIP address to an offset in fl_app_dec.bin."""
    flash = address - CODE_BASE
    if not 0 <= flash - APP_FLASH_BASE < APP_AREA_LEN:
        raise ValueError(f"code address outside app area: {address:#x}")
    return flash - APP_FLASH_BASE


def data_offset(address: int) -> int:
    """Convert a direct-data address to an offset in fl_app_dec.bin."""
    offset = address - DATA_BASE
    if not 0 <= offset < APP_AREA_LEN:
        raise ValueError(f"data address outside app area: {address:#x}")
    return offset


def flash_address(address: int) -> int:
    return address - CODE_BASE


def assemble_routine(source_path: Path, base: int, symbols: dict[str, int], work: Path):
    """Assemble one routine and link it at its final XIP address."""
    source = source_path.read_text(encoding="utf-8")
    obj_path = work / f"{source_path.stem}.o"
    obj_path.write_bytes(asm.assemble_source(source, source_path.name))

    script_path = work / f"{source_path.stem}.ld"
    assignments = "\n".join(f"{name} = {value:#x};" for name, value in symbols.items())
    script_path.write_text(
        f"SECTIONS {{\n  . = {base:#x};\n  .text : {{ *(.text) }}\n{assignments}\n}}\n",
        encoding="utf-8",
    )
    elf_path = work / f"{source_path.stem}.elf"
    opts = ld.parse_args(["-T", str(script_path), str(obj_path), "-o", str(elf_path)])
    linker, data = ld.link(opts)
    if data is None:
        raise RuntimeError(f"link failed for {source_path.name}: {linker.errors}; {linker.warnings}")
    elf_path.write_bytes(data)

    parsed = elf.read(data)
    text = next(section for section in parsed.sections if section.name == ".text")
    if text.addr != base:
        raise RuntimeError(f"unexpected link base for {source_path.name}: {text.addr:#x} != {base:#x}")
    code = bytes(text.data)
    return code, disassemble_and_check(code, base, symbols)


def disassemble_and_check(code: bytes, base: int, symbols: dict[str, int]) -> str:
    """Decode the linked bytes and validate every branch destination."""
    isa_table = table.load(str(ISA_ROOT / "isa" / "pi32v2.toml"))
    external = set(symbols.values())
    expected_calls = [value for name, value in symbols.items() if name.startswith(("I2C_", "OTA_"))]
    calls: list[int] = []
    lines: list[str] = []
    offset = 0
    while offset < len(code):
        decoded = codec.decode(isa_table, code, offset)
        if decoded is None:
            raise RuntimeError(f"undecodable instruction at {base + offset:#x}")
        insn, values, size = decoded
        text = codec.format(insn, values)
        if "n" in insn.fields and insn.group == "branches":
            raw = values["n"]
            relative = codec.value(insn.fields["n"], raw, len(insn.field_bits("n")))
            target = base + offset + size + relative
            if insn.id in ("call.s", "call.l"):
                calls.append(target)
                if target not in external:
                    raise RuntimeError(f"bad external call at {base + offset:#x}: {target:#x}")
            elif insn.id in ("goto.s", "goto.l"):
                if target not in external:
                    raise RuntimeError(f"bad external goto at {base + offset:#x}: {target:#x}")
            elif not base <= target < base + len(code):
                raise RuntimeError(f"local branch leaves routine at {base + offset:#x}: {target:#x}")
            text += f"  ; target={target:#x}"
        lines.append(f"{base + offset:08x}: {code[offset:offset + size].hex(' '):<18} {text}")
        offset += size

    if calls != expected_calls:
        raise RuntimeError(f"call sequence {calls} != expected {expected_calls} at {base:#x}")
    return "\n".join(lines)


def recompute_bank_header(flash: bytearray) -> None:
    """Recalculate and encrypt the 32-byte bank header at flash 0x1000."""
    old_header = jl_enc(bytes(flash[0x1000:0x1020]))
    _, _, _, bank_len = struct.unpack_from("<HHII", old_header, 0)
    if bank_len != BANK_LEN:
        raise ValueError(f"unexpected bank length: {bank_len:#x}")
    raw_region = bytes(flash[APP_FLASH_BASE:APP_FLASH_BASE + bank_len])
    dec_region = sfc(raw_region)
    header = bytearray(
        struct.pack("<HHII", 0, crc16(dec_region), crc16(raw_region), bank_len) + b"\xFF" * 20
    )
    struct.pack_into("<H", header, 0, crc16(header[2:]))
    flash[0x1000:0x1020] = jl_enc(bytes(header))


def verify_image(flash: bytes) -> None:
    """Independently decrypt the result and verify all three header levels."""
    app = sfc(flash[APP_FLASH_BASE:APP_FLASH_BASE + APP_AREA_LEN])
    area_hcrc, area_dcrc, _, area_len = struct.unpack_from("<HHII", app, 0)
    if area_len != APP_AREA_LEN:
        raise RuntimeError(f"bad app_area_head length: {area_len:#x}")
    if area_hcrc != crc16(app[2:0x20]):
        raise RuntimeError("app_area_head hcrc mismatch")
    if area_dcrc != crc16(app[0x20:area_len]):
        raise RuntimeError("app_area_head dcrc mismatch")

    app_hcrc, app_dcrc, app_off, app_len = struct.unpack_from("<HHII", app, 0x20)
    if app_off != APP_BIN_OFF or app_len != APP_BIN_LEN:
        raise RuntimeError("app.bin directory entry changed unexpectedly")
    if app_hcrc != crc16(app[0x22:0x40]):
        raise RuntimeError("app.bin hcrc mismatch")
    if app_dcrc != crc16(app[app_off:app_off + app_len]):
        raise RuntimeError("app.bin dcrc mismatch")

    bank_header = jl_enc(flash[0x1000:0x1020])
    bank_hcrc, bank_dcrc, bank_raw_crc, bank_len = struct.unpack_from("<HHII", bank_header, 0)
    if bank_len != BANK_LEN:
        raise RuntimeError(f"bad bank length: {bank_len:#x}")
    raw_region = flash[APP_FLASH_BASE:APP_FLASH_BASE + bank_len]
    dec_region = sfc(raw_region)
    if bank_hcrc != crc16(bank_header[2:0x20]):
        raise RuntimeError("bank hcrc mismatch")
    if bank_dcrc != crc16(dec_region):
        raise RuntimeError("bank dcrc mismatch")
    if bank_raw_crc != crc16(raw_region):
        raise RuntimeError("bank raw_crc mismatch")


def build_image(stock: bytes, scanner: bytes, ota: bytes) -> tuple[bytes, list[str]]:
    """Patch the decrypted app area, update CRCs, and verify the raw diff."""
    if len(stock) != FLASH_SIZE:
        raise ValueError(f"stock dump must be 2 MiB, got {len(stock):#x}")
    if hashlib.sha256(stock).hexdigest() != EXPECTED_STOCK_SHA256:
        raise ValueError("stock dump SHA-256 does not match the known FL image")

    app = bytearray(sfc(stock[APP_FLASH_BASE:APP_FLASH_BASE + APP_AREA_LEN]))
    if hashlib.sha256(app).hexdigest() != EXPECTED_APP_SHA256:
        raise ValueError("decrypted app area SHA-256 does not match the known image")

    # Validate the actual stock bytes before changing anything.
    if app[code_offset(AT_HANDLER):code_offset(AT_HANDLER) + 2] != bytes.fromhex("78 04"):
        raise RuntimeError("AT dispatcher prologue not found")
    tbb_off = code_offset(TBB_ADDR)
    if app[tbb_off:tbb_off + len(STOCK_TBB)] != STOCK_TBB:
        raise RuntimeError("AT+ jump table differs from the expected stock table")
    if app[data_offset(I2C_DEV_ADDR):data_offset(I2C_DEV_ADDR) + 12] != bytes.fromhex(
        "01 23 22 00 01 01 0d 02 06 00 80 01"
    ):
        raise RuntimeError("I2C descriptor signature not found at 0x601d882")
    for address, prologue in (
        (I2C_START_ADDR, "75 04"),
        (I2C_SEND_ADDR, "77 04"),
        (I2C_STOP_ADDR, "75 04"),
        (OTA_READ_ADDR, "10 04"),
    ):
        off = code_offset(address)
        if app[off:off + 2] != bytes.fromhex(prologue):
            raise RuntimeError(f"helper prologue not found at {address:#x}")

    if len(scanner) > SCAN_SLOT_END - SCAN_ADDR:
        raise RuntimeError(f"scanner is too large: {len(scanner)} > {SCAN_SLOT_END - SCAN_ADDR}")
    if len(ota) > OTA_SLOT_END - OTA_ADDR:
        raise RuntimeError(f"OTA routine is too large: {len(ota)} > {OTA_SLOT_END - OTA_ADDR}")

    # tbb target = address after tbb + 2 * entry.
    app[tbb_off + 1] = (SCAN_ADDR - TBB_ADDR) // 2       # AT+77, index 1
    app[tbb_off + 4] = (OTA_ADDR - TBB_ADDR) // 2        # AT+7A, index 4
    scan_off = code_offset(SCAN_ADDR)
    ota_off = code_offset(OTA_ADDR)
    app[scan_off:scan_off + len(scanner)] = scanner
    app[ota_off:ota_off + len(ota)] = ota

    # app.bin header first, then app_area_head, because the latter covers it.
    app_dcrc = crc16(app[APP_BIN_OFF:APP_BIN_OFF + APP_BIN_LEN])
    struct.pack_into("<H", app, 0x22, app_dcrc)
    struct.pack_into("<H", app, 0x20, crc16(app[0x22:0x40]))
    area_dcrc = crc16(app[0x20:APP_AREA_LEN])
    struct.pack_into("<H", app, 0x02, area_dcrc)
    struct.pack_into("<H", app, 0x00, crc16(app[0x02:0x20]))

    patched = bytearray(stock)
    patched[APP_FLASH_BASE:APP_FLASH_BASE + APP_AREA_LEN] = sfc(bytes(app))
    recompute_bank_header(patched)
    verify_image(bytes(patched))

    # Only the bank/application headers, two jump-table bytes, and the two
    # new routine bodies may differ in the raw encrypted image.
    allowed: list[tuple[int, int, str]] = [
        (0x1000, 0x1020, "bank header"),
        (APP_FLASH_BASE, APP_FLASH_BASE + 0x40, "application headers"),
        (flash_address(TBB_ADDR) + 1, flash_address(TBB_ADDR) + 2, "AT+77 tbb entry"),
        (flash_address(TBB_ADDR) + 4, flash_address(TBB_ADDR) + 5, "AT+7A tbb entry"),
        (flash_address(SCAN_ADDR), flash_address(SCAN_ADDR) + len(scanner), "AT+77 routine"),
        (flash_address(OTA_ADDR), flash_address(OTA_ADDR) + len(ota), "AT+7A routine"),
    ]
    changed = [i for i, (before, after) in enumerate(zip(stock, patched)) if before != after]
    if not changed:
        raise RuntimeError("patch produced no differences")
    for offset in changed:
        if not any(lo <= offset < hi for lo, hi, _ in allowed):
            raise RuntimeError(f"unexpected raw modification at flash {offset:#x}")
        if not (0x1000 <= offset < 0x2000 or 0x7000 <= offset < 0x8000):
            raise RuntimeError(f"modification outside the two patch sectors at {offset:#x}")

    report = [
        f"scanner: {len(scanner)} bytes at {SCAN_ADDR:#x}",
        f"OTA: {len(ota)} bytes at {OTA_ADDR:#x}",
        f"changed raw bytes: {len(changed)}",
        f"app.bin dcrc={app_dcrc:#06x}",
        f"app_area_head dcrc={area_dcrc:#06x}",
    ]
    return bytes(patched), report


def write_outputs(output_dir: Path, image: bytes, stock: bytes, report: str, force: bool) -> None:
    targets = {
        "sp7412rx_pi32v2_diag.bin": image,
        "patch_001000.bin": image[0x1000:0x2000],
        "patch_007000.bin": image[0x7000:0x8000],
        "stock_001000.bin": stock[0x1000:0x2000],
        "stock_007000.bin": stock[0x7000:0x8000],
        "pi32v2_diag_disassembly.txt": (report + "\n").encode("utf-8"),
    }
    existing = [name for name in targets if (output_dir / name).exists()]
    if existing and not force:
        raise FileExistsError(f"refusing to overwrite {existing}; use --force")
    output_dir.mkdir(parents=True, exist_ok=True)
    for name, data in targets.items():
        (output_dir / name).write_bytes(data)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", type=Path, default=STOCK_PATH, help="stock 2 MiB FL dump")
    parser.add_argument(
        "--output-dir", type=Path, default=PATCH_DIR / "output", help="directory for generated files"
    )
    parser.add_argument("--check", action="store_true", help="verify without writing output files")
    parser.add_argument("--force", action="store_true", help="overwrite generated output files")
    args = parser.parse_args()

    stock = args.input.read_bytes()
    PATCH_DIR.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="build-", dir=PATCH_DIR) as temporary:
        work = Path(temporary)
        scanner, scanner_listing = assemble_routine(
            PATCH_DIR / "scanner.S",
            SCAN_ADDR,
            {
                "I2C_START": I2C_START_ADDR,
                "I2C_SEND": I2C_SEND_ADDR,
                "I2C_STOP": I2C_STOP_ADDR,
                "HID_SEND": HID_SEND_ADDR,
            },
            work,
        )
        ota, ota_listing = assemble_routine(
            PATCH_DIR / "ota.S",
            OTA_ADDR,
            {"OTA_READ": OTA_READ_ADDR, "HID_SEND": HID_SEND_ADDR},
            work,
        )

    image, report = build_image(stock, scanner, ota)
    report = "\n".join([*report, "", "AT+77 disassembly:", scanner_listing, "", "AT+7A disassembly:", ota_listing])
    print("\n".join(report.splitlines()[:5]))
    print(f"[+] Full image SHA-256: {hashlib.sha256(image).hexdigest()}")
    print("[+] All assembly, branch, CRC, and strict-diff checks passed")
    if not args.check:
        write_outputs(args.output_dir, image, stock, report, args.force)
        print(f"[+] Wrote generated files in {args.output_dir}")
        print("[+] No flash or HID operation was performed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
