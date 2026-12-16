/* SPDX-License-Identifier: GPL-3.0-only
 * Synthetic GBA Matrix page reads. Build with the POSIX mGBA adapter harness.
 * A page partly beyond the dump should not retain the previous page or cursor. */
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include "mgba_core.c"

enum { SLOT = 0x1c00, PAGE = 512, CART_REG = BASE_CART0 + 0x800100 };
static int failures;

static void page(struct ARMCore* cpu, uint32_t from, unsigned pages) {
    GBAStore32(cpu, CART_REG + 4, from, NULL);
    GBAStore32(cpu, CART_REG + 8, SLOT, NULL);
    GBAStore32(cpu, CART_REG + 12, pages, NULL);
    GBAStore32(cpu, CART_REG, 1, NULL);
}

static void check(struct ARMCore* cpu, const char* label, size_t valid, uint8_t value) {
    size_t misses = 0;
    for (size_t i = 0; i < 2 * PAGE; ++i) {
        uint8_t actual = GBALoad8(cpu, BASE_CART0 + SLOT + i, NULL);
        if (actual != (i < valid ? value : 0xff)) ++misses;
    }
    printf("%s valid=%zu mismatched=%zu first=%02x last=%02x\n", label, valid,
           misses, GBALoad8(cpu, BASE_CART0 + SLOT, NULL),
           GBALoad8(cpu, BASE_CART0 + SLOT + 2 * PAGE - 1, NULL));
    failures += misses != 0;
}

static void exercise(ga_core* c, size_t bytes) {
    uint8_t* cart = calloc(1, bytes);
    assert(cart);
    memcpy(cart + 0xac, "MAS1", 4);
    cart[0xb2] = 0x96;
    const uint32_t idle = 0xeafffffe; /* B . */
    memcpy(cart, &idle, 4);
    memset(cart + 0x2000, 0x77, 2 * PAGE);
    memset(cart + 0x2400, 0x22, 2 * PAGE);
    const size_t last = ((bytes - 1) / PAGE) * PAGE;
    const size_t valid = bytes - last;
    memset(cart + last, 0xba, valid);
    assert(load_game(c, cart, bytes) == GA_OK);
    free(cart);
    assert(c->rom_size == bytes);
    struct GBA* board = c->core->board;
    struct ARMCore* cpu = board->cpu;
    assert(board->memory.matrix.size && !board->memory.linearRom[0]);
    c->core->runFrame(c->core);
    printf("matrix bytes=%zu tail=%zu\n", bytes, valid);
    page(cpu, 0x2000, 2);
    check(cpu, "previous", 1024, 0x77);
    page(cpu, last, 2);
    check(cpu, "tail", valid, 0xba);
    const size_t length = state_size(c);
    void* state = malloc(length);
    assert(state && state_save(c, state, length) == GA_OK);
    page(cpu, 0x2400, 2);
    check(cpu, "replacement", 1024, 0x22);
    assert(state_load(c, state, length) == GA_OK);
    check(cpu, "restored", valid, 0xba);
    free(state);
    reset(c);
    page(cpu, 0x2000, 2);
    page(cpu, last + PAGE, 2);
    if (last + PAGE < 2u * SIZE_CART0) {
        check(cpu, "past-end", 0, 0);
    } else {
        /* The physical page register is 26 bits. A new command at
         * 64 MiB selects page zero, independently of the prior read. */
        for (unsigned i = 0; i < 2 * PAGE; ++i)
            assert(GBALoad8(cpu, BASE_CART0 + SLOT + i, NULL) == c->rom[i]);
        puts("26-bit address wrapped to page zero");
    }
    page(cpu, last, 2);
    check(cpu, "after-reset", valid, 0xba);
}

int main(void) {
    ga_core* c = create(NULL);
    assert(c);
    exercise(c, SIZE_CART0 + 19u);
    exercise(c, 2u * SIZE_CART0 - 1u);
    exercise(c, 2u * SIZE_CART0);
    destroy(c);
    printf("failures=%d\n", failures);
    return failures != 0;
}
