/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Synthetic iNES programs. Observe the emulated CPU and PPU through SRAM,
 * without reading any private mapper state or using an external cartridge. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include "ga_core.h"

static uint8_t cart[16 + 32 * 16384 + 32 * 8192], *code;
static unsigned pc;
static void byte(unsigned v) { assert(pc < 0x1ffa); code[pc++] = v; }
static void word(unsigned v) { byte(v); byte(v >> 8); }
static void load(unsigned addr) { byte(0xad); word(addr); }
static void store(unsigned addr) { byte(0x8d); word(addr); }
static void poke(unsigned addr, unsigned value) { byte(0xa9); byte(value); store(addr); }
static void sample(unsigned addr, unsigned offset) { load(addr); store(0x6000 + offset); }
static void serial(unsigned addr, unsigned value) {
    for (int i = 0; i < 5; ++i) poke(addr, (value >> i) & 1);
}
static void vram(unsigned addr) {
    load(0x2002);
    poke(0x2006, addr >> 8);
    poke(0x2006, addr);
}
static void read_ppu(unsigned addr, unsigned offset) {
    vram(addr);
    load(0x2007); /* Buffered read */
    sample(0x2007, offset);
}

static size_t image(unsigned mapper, unsigned prg, unsigned chr, int irq) {
    size_t n = 16 + prg * 16384 + chr * 8192;
    assert(n <= sizeof(cart));
    memset(cart, 0, n);
    memcpy(cart, "NES\x1a", 4);
    cart[4] = prg;
    cart[5] = chr;
    cart[6] = (mapper << 4) | 2;
    uint8_t* tiles = cart + 16 + prg * 16384;
    for (unsigned i = 0; i < 2 * prg; ++i) memset(cart + 16 + 8192 * i, i, 8192);
    for (unsigned i = 0; i < 8 * chr; ++i) memset(tiles + 1024 * i, i, 1024);
    /* Execute exclusively in the fixed final 8 KiB at $E000. */
    code = tiles - 8192;
    pc = 0;
    byte(0x78); /* SEI */
    poke(0x4017, 0x40); /* No APU frame IRQ */
    sample(0x7fff, 0);
    sample(0x8000, 1);
    switch (mapper) {
    case 1:
        serial(0x8000, 0x1e); /* Switch PRG at $8000, 4 KiB CHR, vertical */
        serial(0xe000, 0x0f);
        sample(0x8000, 2);
        serial(0xa000, 7);
        serial(0xc000, 0x1f);
        read_ppu(0, 3);
        read_ppu(0x1000, 4);
        serial(0xe000, 0x10); /* Disable PRG RAM */
        poke(0x6000, 0xff);
        serial(0xe000, 0);
        sample(0x8000, 5);
        break;
    case 2:
        poke(0x8000, 0xff);
        sample(0x8000, 2);
        poke(0x8000, 1);
        sample(0x8000, 3);
        vram(0x1456);
        poke(0x2007, 0x87);
        read_ppu(0x1456, 4);
        break;
    case 3:
        poke(0x8000, 0xff);
        read_ppu(0, 2);
        poke(0x8000, 1);
        read_ppu(0x1000, 3);
        break;
    case 4:
        poke(0x8000, 6); poke(0x8001, 9);
        sample(0x8000, 2);
        poke(0x8000, 0x47); poke(0x8001, 0xff);
        sample(0x8000, 3);
        sample(0xa800, 4);
        sample(0xc000, 5);
        poke(0x8000, 0); poke(0x8001, 0xff);
        read_ppu(0, 6);
        read_ppu(0x400, 7);
        poke(0x8000, 0x82); poke(0x8001, 5);
        read_ppu(0, 8);
        read_ppu(0x1000, 9);
        poke(0xa001, 0xc0); /* PRG RAM write protected */
        poke(0x6000, 0xff);
        poke(0xa001, 0x80);
        poke(0xa000, 1); /* Horizontal */
        vram(0x2000); poke(0x2007, 0x56);
        read_ppu(0x2400, 10);
        poke(0xa000, 0); /* Vertical */
        read_ppu(0x2800, 11);
        poke(0xc000, 5);
        poke(0xc001, 0);
        if (irq) poke(0xe001, 0);
        poke(0x2000, 0x08); /* Sprite fetches at $1000 */
        poke(0x2001, 0x18);
        byte(0x58); /* CLI */
        break;
    }
    poke(0x600c, 0x5a);
    unsigned stop = 0xe000 + pc;
    byte(0x4c); word(stop);
    unsigned handler = 0xe000 + pc;
    poke(0xe000, 0); /* Acknowledge and disable */
    byte(0xee); word(0x600d); /* INC $600D */
    byte(0x40); /* RTI */
    tiles[-4] = 0; tiles[-3] = 0xe0;
    tiles[-2] = handler; tiles[-1] = handler >> 8;
    return n;
}

static void exercise(unsigned mapper, unsigned prg, unsigned chr, int irq) {
    const ga_core_api* a = ga_core_get_api();
    ga_core* c = a->create(NULL);
    size_t n = image(mapper, prg, chr, irq);
    uint8_t saved[8192] = {0};
    saved[8191] = 0x73;
    assert(a->load_game(c, cart, n) == GA_OK);
    assert(a->save_ram_size(c) == sizeof(saved));
    assert(a->save_ram_load(c, saved, sizeof(saved)) == GA_OK);
    for (int i = 0; i < 3; ++i) assert(a->run_frame(c, NULL) == GA_OK);
    assert(a->save_ram_dirty(c));
    const uint8_t* r = a->save_ram_data(c);
    printf("mapper=%u SRAM", mapper);
    for (int i = 0; i < 14; ++i) printf(" %02x", r[i]);
    puts(""); fflush(stdout);
    assert(r[0] == 0x73 && r[1] == 0 && r[12] == 0x5a && r[13] == irq);
    if (mapper == 1) assert(r[2] == 30 && r[3] == 28 && r[4] == 124 && r[5] == 0);
    if (mapper == 2) assert(r[2] == 30 && r[3] == 2 && r[4] == 0x87);
    if (mapper == 3) assert(r[2] == 24 && r[3] == 12);
    if (mapper == 4) {
        assert(r[2] == 9 && r[3] == 62 && r[4] == 63 && r[5] == 9);
        assert(r[6] == 254 && r[7] == 255 && r[8] == 5 && r[9] == 254);
        assert(r[10] == 0x56 && r[11] == 0x56);
    }
    memcpy(saved, r, sizeof(saved));
    a->unload_game(c);
    assert(a->load_game(c, cart, n) == GA_OK);
    assert(a->save_ram_load(c, saved, sizeof(saved)) == GA_OK);
    assert(!a->save_ram_dirty(c));
    assert(a->load_game(c, cart, n - 1) == GA_ERR_INVALID);
    cart[6] |= 4; /* Trainer */
    assert(a->load_game(c, cart, n) == GA_ERR_INVALID);
    static const uint8_t bad[][3] = {
        {1, 32, 0}, {1, 2, 32}, {2, 2, 1}, {3, 2, 0}, {3, 4, 1},
        {4, 1, 1}, {4, 3, 8}, {4, 4, 3}, {5, 2, 1}, {15, 2, 1},
    };
    for (unsigned i = 0; i < sizeof(bad)/sizeof(*bad); ++i) {
        cart[6] = bad[i][0] << 4;
        cart[4] = bad[i][1];
        cart[5] = bad[i][2];
        assert(a->load_game(c, cart, 16 + 16384 * cart[4] + 8192 * cart[5]) == GA_ERR_INVALID);
    }
    assert(!memcmp(a->save_ram_data(c), saved, sizeof(saved)));
    n = image(mapper, prg, chr, irq);
    cart[6] &= ~2; /* Same mapper without battery */
    assert(a->load_game(c, cart, n) == GA_OK && !a->save_ram_size(c));
    assert(a->save_ram_load(c, saved, sizeof(saved)) == GA_ERR_UNSUPPORTED);
    a->destroy(c);
}

int main(void) {
    exercise(1, 16, 16, 0);
    exercise(2, 16, 0, 0);
    exercise(3, 2, 4, 0);
    exercise(4, 32, 32, 0);
    exercise(4, 32, 32, 1);
    puts("FC mapper 1-4 PASS: PRG/CHR, MMC3 IRQ on/off, mirroring, battery, rejection");
}
