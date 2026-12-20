# PI32v2 Diagnostic Patch (`AT+77` / `AT+7A`)

Optional static patch builder for the `JL701N` (`SP7412 v1.27`) satellite firmware used during `WS201_MOD_V03` (`BR30`) I2C reverse engineering. **Not needed for silencing the wakeup beep.**

```sh
python3 -I pi32v2_patch/patch_pi32v2.py --input path/to/sp7412rx_fl_dump1.bin
# Verify only, without writing outputs:
python3 -I pi32v2_patch/patch_pi32v2.py --input path/to/sp7412rx_fl_dump1.bin --check
```

The script takes a verified stock 2 MiB `FL` dump, assembles `scanner.S` and `ota.S` with a local [`pi32v2-isa`](https://github.com/jvitkauskas/pi32v2-isa) checkout at `./pi32v2-isa/`, links the routines at their final XIP addresses, and verifies every branch target, CRC-16, and raw diff. Outputs are written to `pi32v2_patch/output/` (refuses to overwrite unless `--force` is passed). It never flashes hardware or opens HID nodes.

## Address Mappings

- Code XIP: `virtual = 0x6000000 + flash_offset`, `app_dec_offset = flash_offset - 0x1020`
- Direct data: `virtual = 0x6000000 + app_dec_offset`
- `AT+77`: `tbb[1] = 0x12`, routine at `0x6007956` (72 bytes)
- `AT+7A`: `tbb[4] = 0xb0`, routine at `0x6007a92` (28 bytes)
- Both routines jump to the existing HID reply sender at `0x6007a2a`.

## Reply Formats

- `AT+77`: `SCAN`, total ACK count, followed by up to 59 ACKed even I2C addresses (`0x02..0xFE`, truncated to fit the 64-byte HID report).
- `AT+7A`: four 12-byte blocks for registers `0x81..0x84`: `[reg, ret, 9 read bytes, 0]`.

## Limitations

- Reuses the code slots of stock `AT+fc` and `AT+fb`, which become aliases of the new diagnostics.
- The stock helper `0x6003394` loads descriptor `0x601d882` (adjacent string `WLS_BK58_T1`).
