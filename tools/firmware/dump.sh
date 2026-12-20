#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
TOOL_DIR="${JL_UBOOT_TOOL:-$REPO_ROOT/jl-uboot-tool}"
PYTHON_BIN="${JL_PYTHON:-$TOOL_DIR/.venv/bin/python}"
DEV="${1:-/dev/sg0}"
PREFIX="${2:-sp7412rx}"
OUT_DIR="${3:-$REPO_ROOT/local_backups/dumps}"

mkdir -p "$OUT_DIR"
DUMP1="$OUT_DIR/${PREFIX}_dump1.bin"
DUMP2="$OUT_DIR/${PREFIX}_dump2.bin"

if [[ $EUID -ne 0 ]]; then
    echo "[!] Run with sudo: sudo $0 $*" >&2
    exit 1
fi

if [[ ! -e "$DEV" ]]; then
    echo "[!] Device not found: $DEV" >&2
    exit 1
fi

if [[ ! -x "$PYTHON_BIN" ]]; then
    echo "[!] Python interpreter not found: $PYTHON_BIN" >&2
    echo "[!] Clone jl-uboot-tool with a .venv or set JL_UBOOT_TOOL / JL_PYTHON." >&2
    exit 1
fi

echo "[*] Dump #1 (2 MiB) from $DEV -> $DUMP1"
echo "[*] Dump #2 (2 MiB) from $DEV -> $DUMP2"
cd "$TOOL_DIR"
"$PYTHON_BIN" jluboottool.py --device "$DEV" \
    "read 0x0 0x200000 $DUMP1" \
    "read 0x0 0x200000 $DUMP2"

if [[ -n "${SUDO_USER:-}" ]]; then
    chown "$SUDO_USER:$SUDO_USER" "$DUMP1" "$DUMP2"
fi

echo "[*] Verifying SHA-256..."
sha256sum "$DUMP1" "$DUMP2"
H1=$(sha256sum "$DUMP1" | awk '{print $1}')
H2=$(sha256sum "$DUMP2" | awk '{print $1}')

if [[ "$H1" != "$H2" ]]; then
    echo "[!] ERROR: the two dumps do not match!" >&2
    exit 1
fi

echo "[+] SUCCESS: both dumps match ($H1)."
