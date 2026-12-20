import asyncio
from bleak import BleakScanner
RSR="8283822d-1992-9364-6566-2d6676698267"
async def main():
    found=await BleakScanner.discover(timeout=12,return_adv=True)
    for a,(d,adv) in sorted(found.items(),key=lambda kv:-kv[1][1].rssi):
        flag="  <== RSR" if RSR in [u.lower() for u in adv.service_uuids] else ""
        print(f"{a}  {adv.rssi:4d} dBm  {d.name or adv.local_name or '?'}  {adv.service_uuids}{flag}")
asyncio.run(main())
