#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
TOOL_DIR="${JL_UBOOT_TOOL:-$REPO_ROOT/jl-uboot-tool}"
PYTHON_BIN="${JL_PYTHON:-$TOOL_DIR/.venv/bin/python}"
DEV="${1:-/dev/sg0}"
PATCH_DIR="${2:-$REPO_ROOT/local_backups/dumps}"

PATCH1="$PATCH_DIR/patch_06c000.bin"
PATCH2="$PATCH_DIR/patch_0ad000.bin"
STOCK1="$PATCH_DIR/stock_06c000.bin"
STOCK2="$PATCH_DIR/stock_0ad000.bin"
PRE1="/tmp/pre_06c000.bin"
PRE2="/tmp/pre_0ad000.bin"
VER1="/tmp/verify_06c000.bin"
VER2="/tmp/verify_0ad000.bin"

if [[ $EUID -ne 0 ]]; then
    echo "[!] Run with sudo: sudo $0 $*" >&2
    exit 1
fi

if [[ ! -e "$DEV" ]]; then
    echo "[!] Device not found: $DEV" >&2
    exit 1
fi

for f in "$PATCH1" "$PATCH2" "$STOCK1" "$STOCK2"; do
    if [[ ! -f "$f" ]]; then
        echo "[!] Missing required file: $f" >&2
        exit 1
    fi
done

echo "[*] Pre-check: reading current sectors (0x6c000 and 0xad000) from $DEV..."
cd "$TOOL_DIR"
"$PYTHON_BIN" jluboottool.py --device "$DEV" \
    "read 0x6c000 0x1000 $PRE1" \
    "read 0xad000 0x2000 $PRE2"

if cmp -s "$PATCH1" "$PRE1" && cmp -s "$PATCH2" "$PRE2"; then
    echo "[+] This satellite is already patched silent. Nothing to write."
    exit 0
fi

if ! cmp -s "$STOCK1" "$PRE1" || ! cmp -s "$STOCK2" "$PRE2"; then
    echo "[!] ABORT: flash contents on $DEV match neither stock SP7412 v1.27 nor the silent patch!" >&2
    echo "[!] (e.g., subwoofer or different firmware version — refusing to write blindly.)" >&2
    sha256sum "$STOCK1" "$PRE1" "$STOCK2" "$PRE2" >&2
    exit 1
fi

echo "[+] Stock SP7412 v1.27 confirmed. Writing 3 patched sectors (12 KiB) + read-back..."
"$PYTHON_BIN" jluboottool.py --device "$DEV" \
    "write 0x6c000 $PATCH1" \
    "write 0xad000 $PATCH2" \
    "read 0x6c000 0x1000 $VER1" \
    "read 0xad000 0x2000 $VER2"

echo "[*] Verifying SHA-256 and byte-for-byte match..."
sha256sum "$PATCH1" "$VER1" "$PATCH2" "$VER2"

if ! cmp -s "$PATCH1" "$VER1" || ! cmp -s "$PATCH2" "$VER2"; then
    echo "[!] ERROR: read-back mismatch! Reset cancelled." >&2
    exit 1
fi

echo "[+] Read-back matches 100%. Rebooting satellite..."
"$PYTHON_BIN" jluboottool.py --device "$DEV" "reset"
echo "[+] SUCCESS: silent fl_edw.mp3 patch flashed and satellite rebooted!"
