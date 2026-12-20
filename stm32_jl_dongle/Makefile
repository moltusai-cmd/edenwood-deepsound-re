CC      := arm-none-eabi-gcc
OBJCOPY := arm-none-eabi-objcopy
SIZE    := arm-none-eabi-size
STFLASH := st-flash

CFLAGS  := -mcpu=cortex-m4 -mthumb -O2 -Wall -Wextra -std=c11 \
           -ffreestanding -nostdlib -nostartfiles -Wl,--gc-sections

all: jl_dongle.bin

jl_dongle.elf: main.c stm32f407.ld
	$(CC) $(CFLAGS) -T stm32f407.ld main.c -o $@
	$(SIZE) $@

jl_dongle.bin: jl_dongle.elf
	$(OBJCOPY) -O binary $< $@

flash: jl_dongle.bin
	$(STFLASH) --reset write $< 0x08000000

clean:
	rm -f jl_dongle.elf jl_dongle.bin

.PHONY: all flash clean
