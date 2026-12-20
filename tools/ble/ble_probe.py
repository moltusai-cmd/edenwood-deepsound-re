#!/usr/bin/env python3
"""Read-only BLE GATT probe for the Edenwood Deep Sound dongle (RC-B / RS 0x5352).

Protocol reference: Bluicie/ha-edenwood-deepsound
- BLE name: RC-B, Manufacturer ID 0x5352 ("RS"), payload "RRC2405"
- Service : 8283822d-1992-9364-6566-2d6676698267
- Char    : 82838219-9293-6465-6667-738350524951 (write, write-no-resp, notify)
- Frame   : 5A LEN TYPE payload... SUM  (LEN = len(TYPE + payload + SUM))
- Status  : 0x40 (25-byte payload) pushed automatically after subscribe
"""

import asyncio
from bleak import BleakClient, BleakScanner

SERVICE_UUID = "8283822d-1992-9364-6566-2d6676698267"
CHAR_UUID = "82838219-9293-6465-6667-738350524951"
MANUFACTURER_ID = 0x5352
DEVICE_NAME = "RC-B"

SOURCES = {0x02: "Standby", 0x03: "Bluetooth", 0x05: "Line in", 0x06: "USB", 0x07: "HDMI"}
MODES = {0x00: "Cinema", 0x01: "Music", 0x02: "Preset #2", 0x03: "Standard"}


def build_frame(body: bytes) -> bytes:
    head = bytes((0x5A, len(body) + 1)) + body
    return head + bytes((sum(head) & 0xFF,))


def parse_frame(data: bytes) -> tuple[int, bytes] | None:
    if len(data) < 4 or data[0] != 0x5A:
        return None
    if data[1] != len(data) - 2:
        return None
    if (sum(data[:-1]) & 0xFF) != data[-1]:
        return None
    return data[2], data[3:-1]


def decode_status(payload: bytes) -> None:
    if len(payload) != 25:
        print(f"    (unexpected payload length: {len(payload)} bytes)")
        return
    src = payload[1]
    bt_conn = bool(payload[2])
    vol = payload[4] * 2
    bass = payload[5] - 5
    muted = bool(payload[7])
    surr = payload[8] - 5
    mode = payload[9]
    ch_vols = [payload[12 + ch] - 5 for ch in range(1, 7)]
    ch_dists = [payload[18 + ch] / 10.0 for ch in range(1, 7)]

    print(f"    Source   : {SOURCES.get(src, f'0x{src:02x}')} (power_on={'yes' if src != 0x02 else 'no'})")
    print(f"    BT audio : {'connected' if bt_conn else 'disconnected'}")
    print(f"    Volume   : VOL{vol:02d} (muted={'yes' if muted else 'no'})")
    print(f"    Mode     : {MODES.get(mode, f'0x{mode:02x}')} (byte6=0x{payload[3]:02x}, byte12=0x{payload[9]:02x})")
    print(f"    Bass     : {bass:+d}  |  Surround (ch4): {surr:+d}")
    print(f"    Gains ch1..6     : {[f'{v:+d}' for v in ch_vols]}")
    print(f"    Distances ch1..6 : {[f'{d:.1f}m' for d in ch_dists]}")


async def main() -> None:
    print("[*] Scanning BLE (10 s) for RC-B / Manufacturer ID 0x5352...")
    found = await BleakScanner.discover(timeout=10.0, return_adv=True)
    target = None
    for addr, (dev, adv) in sorted(found.items(), key=lambda kv: -kv[1][1].rssi):
        mfr = adv.manufacturer_data
        name = dev.name or adv.local_name or ""
        if MANUFACTURER_ID in mfr or name == DEVICE_NAME:
            mfr_hex = {hex(k): v.hex() for k, v in mfr.items()}
            print(f"[+] Found: {addr} rssi={adv.rssi} dBm name={name!r} mfr={mfr_hex}")
            target = dev
            break

    if not target:
        print("[-] RC-B dongle not found. Ensure the physical remote screen is turned off.")
        return

    got_status = asyncio.Event()

    def on_notify(_char: object, data: bytearray) -> None:
        raw = bytes(data)
        print(f"  RX ({len(raw):2d} B): {raw.hex(' ')}")
        parsed = parse_frame(raw)
        if parsed and parsed[0] == 0x40:
            decode_status(parsed[1])
            got_status.set()

    # Short session: release the single BLE connection promptly for the physical remote
    async with BleakClient(target, timeout=15.0) as client:
        print(f"[+] Connected (MTU={client.mtu_size})")
        await client.start_notify(CHAR_UUID, on_notify)
        try:
            await asyncio.wait_for(got_status.wait(), timeout=3.0)
        except asyncio.TimeoutError:
            req = build_frame(b"\x10")
            print(f"[*] No auto status -> sending GET_STATUS: {req.hex(' ')}")
            await client.write_gatt_char(CHAR_UUID, req, response=True)
            try:
                await asyncio.wait_for(got_status.wait(), timeout=3.0)
            except asyncio.TimeoutError:
                print("[-] Timed out waiting for 0x40 status response.")
    print("[+] Disconnected cleanly (dongle released for the physical remote).")


if __name__ == "__main__":
    asyncio.run(main())
