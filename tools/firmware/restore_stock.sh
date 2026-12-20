#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
TOOL_DIR="${JL_UBOOT_TOOL:-$REPO_ROOT/jl-uboot-tool}"
PYTHON_BIN="${JL_PYTHON:-$TOOL_DIR/.venv/bin/python}"
DEV="${1:-/dev/sg0}"
STOCK_DIR="${2:-$REPO_ROOT/local_backups/dumps}"

STOCK1="$STOCK_DIR/stock_06c000.bin"
STOCK2="$STOCK_DIR/stock_0ad000.bin"
VER1="/tmp/verify_stock_06c000.bin"
VER2="/tmp/verify_stock_0ad000.bin"

if [[ $EUID -ne 0 ]]; then
    echo "[!] Run with sudo: sudo $0 $*" >&2
    exit 1
fi

if [[ ! -e "$DEV" ]]; then
    echo "[!] Device not found: $DEV" >&2
    exit 1
fi

for f in "$STOCK1" "$STOCK2"; do
    if [[ ! -f "$f" ]]; then
        echo "[!] Missing backup file: $f" >&2
        exit 1
    fi
done

echo "[*] Restoring 3 original sectors (12 KiB) on $DEV + read-back..."
cd "$TOOL_DIR"
"$PYTHON_BIN" jluboottool.py --device "$DEV" \
    "write 0x6c000 $STOCK1" \
    "write 0xad000 $STOCK2" \
    "read 0x6c000 0x1000 $VER1" \
    "read 0xad000 0x2000 $VER2"

echo "[*] Verifying SHA-256 and byte-for-byte match..."
sha256sum "$STOCK1" "$VER1" "$STOCK2" "$VER2"

if ! cmp -s "$STOCK1" "$VER1" || ! cmp -s "$STOCK2" "$VER2"; then
    echo "[!] ERROR: read-back mismatch! Reset cancelled." >&2
    exit 1
fi

echo "[+] Read-back matches 100%. Rebooting satellite..."
"$PYTHON_BIN" jluboottool.py --device "$DEV" "reset"
echo "[+] SUCCESS: stock firmware restored!"
