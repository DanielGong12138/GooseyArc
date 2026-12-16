/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * The generated guest reports both PRG windows and a switched CHR byte. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include "ga_core.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static uint8_t cart[16 + 32768 + 16384];
static uint8_t* pc;

static void store(unsigned address, unsigned value) {
    *pc++ = 0xa9; *pc++ = value;
    *pc++ = 0x8d; *pc++ = address; *pc++ = address >> 8;
}

static void shift(unsigned address, unsigned value) {
    for (int i = 0; i < 5; ++i) store(address, (value >> i) & 1);
}

static void report(unsigned address, unsigned slot) {
    *pc++ = 0xad; *pc++ = address; *pc++ = address >> 8;
    *pc++ = 0x85; *pc++ = slot;
}

static void program(void) {
    uint8_t* prg = cart + 16;
    pc = prg;
    *pc++ = 0x78; /* SEI */
    shift(0xe000, 1);        /* in the default mode $8000 would switch */
    report(0x8200, 0);
    store(0xe000, 0x80);     /* reset must also preserve the fixed mapping */
    report(0x8200, 1);
    shift(0x8000, 8);
    shift(0xe000, 0);        /* now $C000 would switch */
    shift(0xa000, 2);        /* select the second 8 KiB CHR bank */
    unsigned repeat = 0x8000 + (unsigned)(pc - prg);
    report(0xc200, 2);
    store(0x2006, 0);
    store(0x2006, 0);
    report(0x2007, 4);       /* PPU read buffer */
    report(0x2007, 3);
    *pc++ = 0x4c; *pc++ = repeat; *pc++ = repeat >> 8;
    assert(pc - prg < 0x200);
    memcpy(prg + 16384, prg, pc - prg);
    prg[0x200] = 0xa1;
    prg[0x4200] = 0xb2;
    prg[0x7ffd] = 0x80;      /* reset vector $8000 */
    prg[32768] = 0x30;
    prg[32768 + 8192] = 0x31;
}

static int exercise(int nes2, int exponent, unsigned sub) {
    memset(cart, 0, sizeof(cart));
    memcpy(cart, "NES\x1a", 4);
    cart[4] = exponent ? 60 : 2;
    cart[5] = 2;
    cart[6] = 0x10;
    cart[7] = nes2 ? 8 : 0;
    cart[8] = sub << 4;
    cart[9] = exponent ? 15 : 0;
    program();
    const ga_core_api* api = ga_core_get_api();
    ga_core* c = api->create(NULL);
    assert(c);
    int load = api->load_game(c, cart, sizeof(cart));
    printf("%s 1.%u %s load=%d", nes2 ? "NES2" : "iNES", sub,
           exponent ? "exponent" : "standard", load);
    if (load != GA_OK || sub == 6) {
        putchar('\n');
        api->destroy(c);
        return sub != 6 || load != GA_ERR_INVALID;
    }
    assert(!api->save_ram_size(c));
    assert(api->run_frame(c, NULL) == GA_OK);
    size_t n = api->state_size(c);
    void* state = malloc(n);
    assert(state && api->state_save(c, state, n) == GA_OK);
    const uint8_t fixed[] = {0xa1,0xa1,0xb2,0x31};
    const uint8_t banked[] = {0xb2,0xb2,0xa1,0x31};
    for (int restored = 0; restored <= 1; ++restored) {
        if (restored) {
            assert(api->load_game(c, cart, sizeof(cart) - 1) == GA_ERR_INVALID);
            assert(api->load_game(c, cart, sizeof(cart)) == GA_OK);
            assert(api->state_load(c, state, n) == GA_OK);
            assert(api->run_frame(c, NULL) == GA_OK);
        }
        uint8_t readback[4];
        assert(api->memory_read(c, GA_MEM_WORK_RAM, 0, readback, sizeof(readback)) == GA_OK);
        printf(" %s=%02x/%02x/%02x/%02x", restored ? "restored" : "first",
               readback[0], readback[1], readback[2], readback[3]);
        assert(!memcmp(readback, sub == 5 ? fixed : banked, sizeof(readback)));
    }
    if (sub == 5) {
        /* A 16 KiB image with a correct file length still cannot be 1.5. */
        cart[4] = exponent ? 56 : 1;
        assert(api->load_game(c, cart, sizeof(cart) - 16384) == GA_ERR_INVALID);
        cart[4] = exponent ? 60 : 2;
        cart[6] |= 2;
        cart[10] = 0x70;
        assert(api->load_game(c, cart, sizeof(cart)) == GA_ERR_INVALID);
    }
    putchar('\n');
    free(state);
    api->destroy(c);
    return 0;
}

int main(void) {
    setbuf(stdout, NULL);
    int errors = exercise(0, 0, 0);
    errors += exercise(1, 0, 0);
    errors += exercise(1, 0, 5);
    errors += exercise(1, 1, 5);
    errors += exercise(1, 0, 6);
    printf("failures=%d\n", errors);
    return errors != 0;
}
