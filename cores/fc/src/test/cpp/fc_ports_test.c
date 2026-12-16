/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Original 6502 programs. Exercise the actual CPU, controller and PPU buses. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include "ga_core.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static const ga_core_api* api;
static ga_core* core;
static uint8_t cart[16 + 16 * 16384];
static uint8_t *entry, *pc;

static void cartridge(unsigned banks, unsigned mapper, unsigned sub) {
    memset(cart, 0, sizeof(cart));
    memcpy(cart, "NES\x1a", 4);
    cart[4] = banks;
    cart[6] = (mapper << 4) | 1; /* vertical */
    cart[7] = (mapper & 0xf0) | 8;
    cart[8] = sub << 4;
    cart[11] = 7; /* 8 KiB CHR RAM */
    cart[15] = 1;
    for (unsigned i = 0; i < banks; ++i) cart[16 + i * 16384 + 0x200] = 0xb0 + i;
    entry = pc = cart + 16 + (banks - 1) * 16384;
    entry[16384 - 3] = 0xc0;
    *pc++ = 0x78; /* SEI */
}

static void write_byte(unsigned addr, unsigned value) {
    const uint8_t op[] = {0xa9, value, 0x8d, addr, addr >> 8}; /* LDA #value, STA addr */
    memcpy(pc, op, sizeof(op));
    pc += sizeof(op);
}

static void read_byte(unsigned addr, unsigned dest) {
    const uint8_t op[] = {0xad, addr, addr >> 8, 0x85, dest}; /* LDA addr, STA zp */
    memcpy(pc, op, sizeof(op));
    pc += sizeof(op);
}

static void start(const uint8_t* repeat, unsigned buttons, uint8_t* out, size_t count) {
    unsigned loop = 0xc000 + (unsigned)(repeat - entry);
    assert(pc + 3 <= entry + 0x200);
    pc[0] = 0x4c; pc[1] = loop; pc[2] = loop >> 8;
    assert(api->load_game(core, cart, 16 + cart[4] * 16384) == GA_OK);
    ga_input_state input = {.buttons = buttons};
    assert(api->run_frame(core, &input) == GA_OK);
    assert(api->memory_read(core, GA_MEM_WORK_RAM, 0, out, count) == GA_OK);
}

static void poll_pads(void) {
    cartridge(2, 0, 0);
    write_byte(0x4016, 1);
    for (unsigned i = 0; i < 11; ++i) {
        if (i == 2) write_byte(0x4016, 0); /* latch */
        if (i == 3) write_byte(0x4016, 4); /* change OUT2, leave strobe low */
        if (i == 5) write_byte(0x4016, 0); /* still low */
        read_byte(0x4016, 2*i);
        read_byte(0x4017, 2*i + 1);
    }
    uint8_t data[22];
    start(pc, GA_BTN_B | GA_BTN_SELECT | GA_BTN_LEFT |
          ((GA_BTN_A | GA_BTN_START | GA_BTN_DOWN | GA_BTN_RIGHT) << 16), data, sizeof(data));
    const unsigned bits[2] = {0x146, 0x1a9}; /* ninth read shifts in 1 */
    for (unsigned i = 0; i < 11; ++i) for (unsigned port = 0; port < 2; ++port) {
        unsigned bit = i < 2 ? 0 : i - 2;
        unsigned expected = 0x40 | ((bits[port] >> bit) & 1);
        printf("poll %u P%u %02x expected %02x\n", i, port + 1, data[i*2 + port], expected);
        assert(data[i*2 + port] == expected);
    }
}

static void ppu_address(unsigned addr) {
    write_byte(0x2006, addr >> 8);
    write_byte(0x2006, addr);
}

static void nametable(unsigned sub) {
    cartridge(8, 71, sub);
    ppu_address(0x2000);
    write_byte(0x2007, 0x39);
    ppu_address(0x2400);
    read_byte(0x2007, 4); read_byte(0x2007, 4);
    write_byte(0xc000, 5);
    write_byte(0x8000, 0);
    ppu_address(0x2000);
    write_byte(0x2007, 0xa5);
    write_byte(0x9000, 0x10);
    ppu_address(0x2400);
    write_byte(0x2007, 0x5a);
    write_byte(0x8000, 0);
    ppu_address(0x2c00);
    read_byte(0x2007, 0); read_byte(0x2007, 0); /* buffered reads */
    write_byte(0x9fff, 0x10);
    write_byte(0xa000, 0); /* no register here */
    const uint8_t* repeat = pc; /* No further mapper writes after restoring a slot. */
    ppu_address(0x2800);
    read_byte(0x2007, 5); read_byte(0x2007, 1); /* vblank may interrupt between reads */
    read_byte(0x8200, 2);
    read_byte(0xc200, 3);
    uint8_t data[5];
    start(repeat, 0, data, sizeof(data));
    assert(data[0] == (sub ? 0xa5 : 0x5a) && data[1] == (sub ? 0x5a : 0xa5));
    assert(data[2] == 0xb5 && data[3] == 0xb7);
    assert(data[4] == (sub ? 0x39 : 0));
    printf("NES2 71.%u nametables %02x %02x PRG %02x %02x\n", sub, data[0], data[1], data[2], data[3]);
    if (!sub) return;

    size_t bytes = api->state_size(core);
    void* snapshot = malloc(bytes);
    assert(snapshot && api->state_save(core, snapshot, bytes) == GA_OK);
    assert(api->load_game(core, cart, 16 + 8 * 16384) == GA_OK);
    assert(api->state_load(core, snapshot, bytes) == GA_OK);
    free(snapshot);
    /* Conditional RAW patches compare the mapped bank byte, never the cold boot bank. */
    assert(api->cheat_set(core, 0, 1, "8200:B5:39\nC200:B0:EE", 13) == GA_OK);
    for (int patched = 1; patched >= 0; --patched) {
        assert(api->run_frame(core, NULL) == GA_OK);
        assert(api->memory_read(core, GA_MEM_WORK_RAM, 0, data, sizeof(data)) == GA_OK);
        assert(data[1] == 0x5a && data[2] == (patched ? 0x39 : 0xb5) && data[3] == 0xb7);
        api->cheat_clear(core);
    }
    puts("PASS: cold restore keeps 71.1 CIRAM and PRG selection, conditional RAW on/off");
}

int main(void) {
    setbuf(stdout, NULL);
    api = ga_core_get_api();
    core = api->create(NULL);
    assert(core);
    poll_pads();
    nametable(0);
    nametable(1);
    cart[8] = 0x20;
    assert(api->load_game(core, cart, 16 + 8 * 16384) == GA_ERR_INVALID);
    cart[8] = 0x10; cart[10] = 7;
    assert(api->load_game(core, cart, 16 + 8 * 16384) == GA_ERR_INVALID);
    cart[10] = 0; cart[4] = 16;
    assert(api->load_game(core, cart, sizeof(cart)) == GA_ERR_INVALID);
    api->destroy(core);
    puts("PASS: two controller shift registers and NES 2.0 mapper 71.0 / 71.1");
    return 0;
}
