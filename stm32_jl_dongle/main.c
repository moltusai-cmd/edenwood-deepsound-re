#include <stdint.h>

typedef struct {
    volatile uint32_t CR;
    volatile uint32_t PLLCFGR;
    volatile uint32_t CFGR;
    volatile uint32_t CIR;
    volatile uint32_t AHB1RSTR;
    volatile uint32_t AHB2RSTR;
    volatile uint32_t AHB3RSTR;
    volatile uint32_t RESERVED0;
    volatile uint32_t APB1RSTR;
    volatile uint32_t APB2RSTR;
    volatile uint32_t RESERVED1[2];
    volatile uint32_t AHB1ENR;
    volatile uint32_t AHB2ENR;
    volatile uint32_t AHB3ENR;
} rcc_t;

typedef struct {
    volatile uint32_t MODER;
    volatile uint32_t OTYPER;
    volatile uint32_t OSPEEDR;
    volatile uint32_t PUPDR;
    volatile uint32_t IDR;
    volatile uint32_t ODR;
    volatile uint32_t BSRR;
    volatile uint32_t LCKR;
    volatile uint32_t AFR[2];
} gpio_t;

#define RCC        ((rcc_t *)0x40023800u)
#define GPIOA      ((gpio_t *)0x40020000u)
#define GPIOB      ((gpio_t *)0x40020400u)
#define GPIOD      ((gpio_t *)0x40020C00u)

#define DEMCR      (*(volatile uint32_t *)0xE000EDFCu)
#define DWT_CTRL   (*(volatile uint32_t *)0xE0001000u)
#define DWT_CYCCNT (*(volatile uint32_t *)0xE0001004u)

#define RCC_CR_HSEON      (1u << 16)
#define RCC_CR_HSERDY     (1u << 17)
#define RCC_CFGR_SW_MASK  0x3u
#define RCC_CFGR_SW_HSE   0x1u
#define RCC_CFGR_SWS_MASK (0x3u << 2)
#define RCC_CFGR_SWS_HSE  (0x1u << 2)

#define RCC_AHB1ENR_GPIOA (1u << 0)
#define RCC_AHB1ENR_GPIOB (1u << 1)
#define RCC_AHB1ENR_GPIOD (1u << 3)

#define PIN_DP      0u  /* PB0 = D+ (Vert) */
#define PIN_DM      1u  /* PB1 = D- (Blanc) */
#define PIN_BTN     0u  /* PA0 = USER button (active high) */

#define LED_GREEN   12u /* PD12 = DONE (PB0/PB1 Hi-Z) */
#define LED_ORANGE  13u /* PD13 = D+ pull-up detected + SOF train */
#define LED_RED     14u /* PD14 = HSE fallback warning */
#define LED_BLUE    15u /* PD15 = ARMED / sending 0x16EF */

#define JL_USB_KEY  0x16EFu

extern uint32_t _estack;
extern uint32_t _sidata;
extern uint32_t _sdata;
extern uint32_t _edata;
extern uint32_t _sbss;
extern uint32_t _ebss;

int main(void);

void Reset_Handler(void) {
    uint32_t *src = &_sidata;
    uint32_t *dst = &_sdata;
    while (dst < &_edata) {
        *dst++ = *src++;
    }
    dst = &_sbss;
    while (dst < &_ebss) {
        *dst++ = 0u;
    }
    (void)main();
    while (1) {
    }
}

__attribute__((section(".isr_vector"), used))
void (* const isr_vector[2])(void) = {
    (void (*)(void))&_estack,
    Reset_Handler
};

static uint32_t cycles_per_us = 16u;

static inline void delay_cycles(uint32_t cycles) {
    uint32_t start = DWT_CYCCNT;
    while ((uint32_t)(DWT_CYCCNT - start) < cycles) {
    }
}

static inline void delay_us(uint32_t us) {
    delay_cycles(us * cycles_per_us);
}

static inline void delay_ms(uint32_t ms) {
    while (ms--) {
        delay_us(1000u);
    }
}

static inline void gpio_set_mode(gpio_t *port, uint32_t pin, uint32_t mode) {
    uint32_t shift = pin * 2u;
    port->MODER = (port->MODER & ~(0x3u << shift)) | ((mode & 0x3u) << shift);
}

static inline void gpio_set_pupd(gpio_t *port, uint32_t pin, uint32_t pupd) {
    uint32_t shift = pin * 2u;
    port->PUPDR = (port->PUPDR & ~(0x3u << shift)) | ((pupd & 0x3u) << shift);
}

static inline void gpio_set_speed(gpio_t *port, uint32_t pin, uint32_t speed) {
    uint32_t shift = pin * 2u;
    port->OSPEEDR = (port->OSPEEDR & ~(0x3u << shift)) | ((speed & 0x3u) << shift);
}

static inline void led_on(uint32_t pin) {
    GPIOD->BSRR = (1u << pin);
}

static inline void led_off(uint32_t pin) {
    GPIOD->BSRR = (1u << (pin + 16u));
}

static inline uint32_t button_pressed(void) {
    return (GPIOA->IDR & (1u << PIN_BTN)) != 0u;
}

static inline void line_pp_low(uint32_t pin) {
    GPIOB->OTYPER &= ~(1u << pin);         /* Push-Pull */
    gpio_set_pupd(GPIOB, pin, 0u);         /* No pull */
    gpio_set_speed(GPIOB, pin, 2u);        /* Fast speed */
    GPIOB->BSRR = (1u << (pin + 16u));     /* Drive 0 V */
    gpio_set_mode(GPIOB, pin, 1u);         /* Output mode */
}

static inline void line_pp_high(uint32_t pin) {
    GPIOB->OTYPER &= ~(1u << pin);         /* Push-Pull */
    gpio_set_pupd(GPIOB, pin, 0u);         /* No pull */
    gpio_set_speed(GPIOB, pin, 2u);        /* Fast speed */
    GPIOB->BSRR = (1u << pin);             /* Drive 3.3 V */
    gpio_set_mode(GPIOB, pin, 1u);         /* Output mode */
}

static inline void lines_float(void) {
    gpio_set_pupd(GPIOB, PIN_DP, 0u);      /* No pull */
    gpio_set_pupd(GPIOB, PIN_DM, 0u);      /* No pull */
    gpio_set_mode(GPIOB, PIN_DP, 3u);      /* Analog mode = true Hi-Z */
    gpio_set_mode(GPIOB, PIN_DM, 3u);      /* Analog mode = true Hi-Z */
}

static void init_clocks_and_dwt(void) {
    /* Enable GPIOA, GPIOB, GPIOD */
    RCC->AHB1ENR |= RCC_AHB1ENR_GPIOA | RCC_AHB1ENR_GPIOB | RCC_AHB1ENR_GPIOD;

    /* Configure PD12..PD15 as push-pull LED outputs */
    for (uint32_t p = LED_GREEN; p <= LED_BLUE; p++) {
        led_off(p);
        GPIOD->OTYPER &= ~(1u << p);
        gpio_set_pupd(GPIOD, p, 0u);
        gpio_set_mode(GPIOD, p, 1u);
    }

    /* Configure PA0 USER button as input (board has external pull-down) */
    gpio_set_mode(GPIOA, PIN_BTN, 0u);
    gpio_set_pupd(GPIOA, PIN_BTN, 0u);

    /* Enable 8.000 MHz HSE crystal with timeout fallback to 16 MHz HSI */
    RCC->CR |= RCC_CR_HSEON;
    uint32_t timeout = 500000u;
    while (((RCC->CR & RCC_CR_HSERDY) == 0u) && (timeout > 0u)) {
        timeout--;
    }

    if ((RCC->CR & RCC_CR_HSERDY) != 0u) {
        RCC->CFGR = (RCC->CFGR & ~RCC_CFGR_SW_MASK) | RCC_CFGR_SW_HSE;
        timeout = 500000u;
        while (((RCC->CFGR & RCC_CFGR_SWS_MASK) != RCC_CFGR_SWS_HSE) && (timeout > 0u)) {
            timeout--;
        }
        if ((RCC->CFGR & RCC_CFGR_SWS_MASK) == RCC_CFGR_SWS_HSE) {
            cycles_per_us = 8u;
        } else {
            cycles_per_us = 16u;
            led_on(LED_RED);
        }
    } else {
        cycles_per_us = 16u;
        led_on(LED_RED);
    }

    /* Enable DWT cycle counter */
    DEMCR |= (1u << 24);
    DWT_CYCCNT = 0u;
    DWT_CTRL |= (1u << 0);
}

static void send_usb_key(uint16_t key, uint32_t clk_pin, uint32_t data_pin) {
    for (int bit = 15; bit >= 0; bit--) {
        line_pp_low(clk_pin);
        delay_us(3u);

        if ((key >> bit) & 1u) {
            line_pp_high(data_pin);
        } else {
            line_pp_low(data_pin);
        }
        delay_us(6u);

        /* Target samples data on rising edge of clk_pin */
        line_pp_high(clk_pin);
        delay_us(10u);
    }
}

static uint32_t check_dp_pullup(void) {
    /*
     * Configure PB0 (D+) and PB1 (D-) as inputs with internal ~40 kOhm pull-down.
     * Unpowered or idle target stays 0/0.
     * Once JL701N accepts 0x16EF and enters SOF-calibration mode, it enables its
     * 1.5 kOhm Full-Speed pull-up on D+ => PB0=1, PB1=0 (0x1).
     */
    gpio_set_mode(GPIOB, PIN_DP, 0u);
    gpio_set_mode(GPIOB, PIN_DM, 0u);
    gpio_set_pupd(GPIOB, PIN_DP, 2u);
    gpio_set_pupd(GPIOB, PIN_DM, 2u);
    delay_us(20u);

    if ((GPIOB->IDR & 0x3u) != 0x1u) {
        return 0u;
    }

    uint32_t start = DWT_CYCCNT;
    uint32_t confirm_cycles = 100u * cycles_per_us;
    while ((uint32_t)(DWT_CYCCNT - start) < confirm_cycles) {
        if ((GPIOB->IDR & 0x3u) != 0x1u) {
            return 0u;
        }
    }

    return 1u;
}

static void send_sof_train(uint32_t ms) {
    uint32_t period = 1000u * cycles_per_us;
    lines_float();

    uint32_t next_edge = DWT_CYCCNT;
    for (uint32_t i = 0u; i < ms; i++) {
        while ((int32_t)(DWT_CYCCNT - next_edge) < 0) {
        }
        /* Open-Drain pull LOW on D+ for 4 us, then release so target 1.5k pull-up restores 3.3 V */
        GPIOB->OTYPER |= (1u << PIN_DP);
        gpio_set_pupd(GPIOB, PIN_DP, 0u);
        gpio_set_speed(GPIOB, PIN_DP, 2u);
        GPIOB->BSRR = (1u << (PIN_DP + 16u));
        gpio_set_mode(GPIOB, PIN_DP, 1u);
        delay_us(4u);
        gpio_set_mode(GPIOB, PIN_DP, 0u);
        next_edge += period;
    }

    lines_float();
}

int main(void) {
    init_clocks_and_dwt();
    lines_float();

    while (1) {
        /* ARMED: alternate 8 frames Polarity A and 8 frames Polarity B */
        led_off(LED_GREEN);
        led_off(LED_ORANGE);

        uint32_t frame_idx = 0u;
        uint32_t polarity_b = 0u;
        uint32_t blink_div = 0u;
        uint32_t blue_state = 1u;
        led_on(LED_BLUE);

        while (1) {
            if (polarity_b == 0u) {
                /* Polarity A: clk = PB0 (D+), data = PB1 (D-) */
                send_usb_key(JL_USB_KEY, PIN_DP, PIN_DM);
            } else {
                /* Polarity B: clk = PB1 (D-), data = PB0 (D+) */
                send_usb_key(JL_USB_KEY, PIN_DM, PIN_DP);
            }

            if (check_dp_pullup() || button_pressed()) {
                break;
            }

            frame_idx++;
            if (frame_idx >= 8u) {
                frame_idx = 0u;
                polarity_b ^= 1u;
            }

            blink_div++;
            if (blink_div >= 120u) {
                blink_div = 0u;
                blue_state ^= 1u;
                if (blue_state) {
                    led_on(LED_BLUE);
                } else {
                    led_off(LED_BLUE);
                }
            }
        }

        /* ACK: send 500 ms crystal-accurate SOF train so JL701N latches into BR28UBOOT1.00 */
        led_off(LED_BLUE);
        led_on(LED_ORANGE);
        send_sof_train(500u);
        lines_float();
        while (button_pressed()) {
        }

        /* DONE: PB0/PB1 Analog Hi-Z, Green LED ON until PA0 press-and-release */
        led_off(LED_ORANGE);
        led_on(LED_GREEN);

        while (!button_pressed()) {
        }
        delay_ms(50u);
        while (button_pressed()) {
        }
        delay_ms(50u);
    }
}
