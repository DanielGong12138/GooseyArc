/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Generated Color Dreams programs with independent CPU and pattern-table markers.
 * No cart RAM: the emulated 6502 reports mapped bytes through its internal RAM. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "ga_core.h"

static uint8_t cart[16 + 128 * 1024 + 128 * 1024];

static int exercise(int nes2, int exponent, uint8_t sub) {
    /* All four 32 KiB PRG banks execute identical code across the bank switch. */
    static const uint8_t program[] = {
        0x78, 0xa9,0xd3, 0x8d,0x00,0xc1,    /* SEI, LDA #$D3, STA $C100 */
        0xad,0x00,0x82, 0x85,0x00,         /* lower PRG marker */
        0xad,0x00,0xc2, 0x85,0x01,         /* upper PRG marker */
        0xa9,0, 0x8d,6,0x20, 0x8d,6,0x20, /* PPU address $0000 */
        0xad,7,0x20, 0xad,7,0x20, 0x85,2, /* discard buffered read, check actual CHR */
        0x4c,0x06,0x80                    /* repeat reads without a second bank write */
    };
    memset(cart, 0, sizeof(cart));
    memcpy(cart, "NES\x1a", 4);
    cart[4] = exponent ? 17 << 2 : 8;
    cart[5] = exponent ? 17 << 2 : 16;
    cart[6] = 0xb0;
    cart[7] = nes2 ? 8 : 0;
    cart[8] = sub << 4;
    cart[9] = exponent ? 0xff : 0;
    for (int i = 0; i < 4; ++i) {
        uint8_t* prg = cart + 16 + i * 32768;
        memcpy(prg, program, sizeof(program));
        prg[0x4100] = 0x52; /* $D3 AND $52 selects PRG 2 and CHR 5, not bank zero. */
        prg[0x0200] = 2 * i;
        prg[0x4200] = 2 * i + 1;
        prg[0x7ffd] = 0x80;
    }
    for (int i = 0; i < 16; ++i) cart[16 + 131072 + i * 8192] = i;
    const ga_core_api* api = ga_core_get_api();
    ga_core* c = api->create(NULL);
    assert(c);
    int load = api->load_game(c, cart, sizeof(cart));
    printf("%s 11.%d %s load=%d", nes2 ? "NES2" : "iNES", sub,
           exponent ? "exponent" : "standard", load);
    if (sub > 2 || load != GA_OK) {
        putchar('\n');
        api->destroy(c);
        return sub > 2 ? load != GA_ERR_INVALID : 1;
    }
    assert(!api->save_ram_size(c));
    assert(api->run_frame(c, NULL) == GA_OK);
    size_t n = api->state_size(c);
    void* state = malloc(n);
    assert(state && api->state_save(c, state, n) == GA_OK);
    uint8_t expected[] = {sub == 2 ? 4 : 6, sub == 2 ? 5 : 7, sub == 2 ? 5 : 13};
    for (int restored = 0; restored < 2; ++restored) {
        if (restored) {
            assert(api->load_game(c, cart, sizeof(cart)-1) == GA_ERR_INVALID);
            assert(api->load_game(c, cart, sizeof(cart)) == GA_OK);
            assert(api->state_load(c, state, n) == GA_OK);
            assert(api->run_frame(c, NULL) == GA_OK);
        }
        uint8_t r[3] = {0};
        assert(api->memory_read(c, GA_MEM_WORK_RAM, 0, r, sizeof(r)) == GA_OK);
        printf(" %s=%d/%d/%d", restored ? "restored" : "banks", r[0], r[1], r[2]);
        assert(memcmp(r, expected, sizeof(r)) == 0);
    }
    putchar('\n');
    free(state);
    api->destroy(c);
    return 0;
}

int main(void) {
    int errors = exercise(0, 0, 0);
    errors += exercise(1, 0, 0);
    errors += exercise(1, 0, 1);
    errors += exercise(1, 1, 2);
    errors += exercise(1, 0, 3);
    printf("failures=%d\n", errors);
    return errors != 0;
}
