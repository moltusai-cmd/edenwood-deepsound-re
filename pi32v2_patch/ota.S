/* PI32v2 AT+7A: read stock OTA registers 0x81..0x84.
 * Each 12-byte block is [register, return, 9 data bytes, zero].
 * The handler has already zeroed r8[4..63], so the fourth byte of each
 * block remains zero without an additional store.
 */
.text
start:
    r4 = 0x81
    r7 = r8
loop:
    r0 = r4
    r1 = r7 + 2
    call OTA_READ
    b[r7+0] = r4
    b[r7+1] = r0
    r7 += 12
    r4 += 1
    if (r4 != 0x85) goto loop
    goto HID_SEND
