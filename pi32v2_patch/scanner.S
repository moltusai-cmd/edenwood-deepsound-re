/* PI32v2 AT+77: bounded I2C address scan.
 * r8 = 64-byte HID response buffer on entry; r4-r15 are callee-preserved.
 * Response: "SCAN", total ACK count, then at most 59 ACK addresses.
 */
.text
start:
    r0 = 0x4E414353             /* "SCAN" in little-endian byte order */
    [r8+0] = r0
    r4 = 0x601D882              /* stock direct-data I2C descriptor */
    r5 = 2                      /* first even 8-bit address */
    r6 = 0                      /* total ACK count */
    r7 = r8 + 5                 /* first free response byte */
loop:
    r0 = r4
    call I2C_START
    r0 = r4
    r1 = r5
    call I2C_SEND
    if (r0 == 0) goto stop      /* NACK: no address to record */
    r6 += 1
    r0 = r8 + 64
    if (r7 >= r0) goto stop     /* never write past the 64-byte report */
    b[r7++=1] = r5
stop:
    r0 = r4
    call I2C_STOP
    r5 += 2
    if (r5 != 256) goto loop
    b[r8+4] = r6                /* total count; list is truncated at 59 */
    goto HID_SEND
