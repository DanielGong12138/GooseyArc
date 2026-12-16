/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Original 6502 test program. No ROM, save or machine state is read from disk. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "ga_core.h"

enum { PRG = 512 * 1024, CHR = 256 * 1024, TRAINER = 512, SAVE = 8192 };
static uint8_t rom[16 + TRAINER + PRG + CHR];
static uint8_t battery[SAVE];

static void make_cart(int nes2, int write_enabled) {
    memset(rom, 0, sizeof(rom));
    memcpy(rom, "NES\x1a", 4);
    rom[4] = nes2 ? 19 << 2 : 32;
    rom[5] = nes2 ? 18 << 2 : 32;
    rom[6] = 0x46; /* MMC3, battery and trainer */
    if (nes2) {
        rom[7] = 8;
        rom[9] = 0xff;
        rom[10] = 0x70;
    }
    memset(rom + 16, 0x4d, TRAINER);
    uint8_t* end = rom + 16 + TRAINER + PRG;
    uint8_t program[] = {
        0x78,                                      /* SEI */
        0xa9,0x00, 0x8d,0x01,0xa0,               /* disable RAM */
        0xa9,0x44, 0x8d,0x00,0x60,               /* ignore $6000 write */
        0xa9,0xc0, 0x8d,0x01,0xa0,               /* enable read, protect write */
        0xa9,0x55, 0x8d,0xff,0x7f,               /* ignore $7fff write */
        0xad,0x00,0x70, 0x85,0x02,               /* capture saved value over trainer */
        0xa9,write_enabled ? 0x80 : 0xc0, 0x8d,0x01,0xa0,
        0xa9,0x66, 0x8d,0x00,0x70,
        0xa9,0xc0, 0x8d,0x01,0xa0,
        0xad,0x00,0x70, 0x85,0x03,               /* record result before saving state */
        0xa9,0x99, 0x8d,0x00,0x70, 0x4c,0x00,0xe0 /* repeat protected write forever */
    };
    program[sizeof(program)-2] = (uint8_t)(sizeof(program)-8);
    memcpy(end - 8192, program, sizeof(program));
    for (int i = 6; i > 0; i -= 2) end[1-i] = 0xe0;
}

static void exercise(int nes2, int write_enabled) {
    make_cart(nes2, write_enabled);
    const ga_core_api* a = ga_core_get_api();
    ga_core* c = a->create(NULL);
    assert(c && a->load_game(c, rom, sizeof(rom)) == GA_OK);
    assert(a->save_ram_size(c) == SAVE && a->save_ram_data(c)[0x1000] == 0x4d);
    for (unsigned i = 0; i < SAVE; ++i) battery[i] = (uint8_t)(i * 13 + 0x17);
    assert(a->save_ram_load(c, battery, SAVE) == GA_OK && !a->save_ram_dirty(c));
    assert(a->run_frame(c, NULL) == GA_OK);
    uint8_t observed[2];
    assert(a->memory_read(c, GA_MEM_WORK_RAM, 2, observed, sizeof(observed)) == GA_OK);
    assert(observed[0] == 0x17 && observed[1] == (write_enabled ? 0x66 : 0x17));
    battery[0x1000] = observed[1];
    assert(a->save_ram_dirty(c) == write_enabled && !memcmp(a->save_ram_data(c), battery, SAVE));
    size_t n = a->state_size(c);
    void* state = malloc(n);
    assert(state && a->state_save(c, state, n) == GA_OK);
    /* Failed replacements must preserve the dirty flag as well as the bytes. */
    assert(a->save_ram_load(c, rom, SAVE - 1) == GA_ERR_INVALID);
    assert(a->load_game(c, rom, sizeof(rom) - 1) == GA_ERR_INVALID);
    assert(a->save_ram_dirty(c) == write_enabled && !memcmp(a->save_ram_data(c), battery, SAVE));
    a->save_ram_mark_clean(c);
    assert(a->state_load(c, state, n) == GA_OK && !a->save_ram_dirty(c));
    assert(a->run_frame(c, NULL) == GA_OK && !a->save_ram_dirty(c));
    a->reset(c);
    assert(a->run_frame(c, NULL) == GA_OK && !a->save_ram_dirty(c));
    assert(!memcmp(a->save_ram_data(c), battery, SAVE));
    printf("%s %zu bytes, $7000 %02x -> %02x, trainer, dirty, state, reset, rejection OK\n",
           nes2 ? "NES 2.0 exponent" : "iNES", sizeof(rom), observed[0], observed[1]);
    free(state);
    a->destroy(c);
}

int main(void) {
    for (int format = 0; format < 2; ++format)
        for (int writes = 0; writes < 2; ++writes) exercise(format, writes);
    return 0;
}
