/* SPDX-License-Identifier: GPL-3.0-only
 * Standalone test. Link the host mGBA adapter objects except dma.c, which
 * is included here to step its private DMA3 worker without CPU execution.
 * All images and battery contents are synthetic and stay in memory. */
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include "mgba_core.c"
#include "gba/dma.c"

enum { HIGH = BASE_CART2_EX, PORT = BASE_CART_SRAM - 256, BUF = BASE_WORKING_RAM + 0x1000 };
static unsigned failures;

static void transfer(struct GBA* g, uint32_t source, uint32_t dest, unsigned count) {
    struct GBADMA dma = { .nextSource = source, .nextDest = dest, .count = count, .nextCount = count };
    for (unsigned i = 0; i < count; ++i) GBADMAService(g, 3, &dma);
}

static void check_half(struct GBA* g, uint32_t addr, unsigned expected) {
    unsigned cpu = GBALoad16(g->cpu, addr, NULL);
    transfer(g, addr, BUF, 1);
    unsigned dma = GBALoad16(g->cpu, BUF, NULL);
    printf("%08x want=%04x cpu=%04x dma=%04x\n", addr, expected, cpu, dma);
    failures += cpu != expected || dma != expected;
}

/* One serial request for an 8-byte page, followed by the 68-bit chip response. */
static void serial_page(ga_core* c, uint32_t port, unsigned bits) {
    struct GBA* g = c->core->board;
    const unsigned page = bits == 6 ? 63 : 1023;
    const uint8_t data[8] = {0x81, 0x42, 0x24, 0x18, 0xcc, 0xaa, 0x02, 0xfd};
    for (unsigned read = 0; read <= 1; ++read) {
        GBAStore16(g->cpu, BUF, 1, NULL);
        GBAStore16(g->cpu, BUF + 2, read, NULL);
        unsigned count = 2;
        for (unsigned i = bits; i; --i)
            GBAStore16(g->cpu, BUF + 2 * count++, (page >> (i - 1)) & 1, NULL);
        if (!read) for (unsigned i = 0; i < 64; ++i)
            GBAStore16(g->cpu, BUF + 2 * count++, (data[i / 8] >> (7 - i % 8)) & 1, NULL);
        GBAStore16(g->cpu, BUF + 2 * count++, 0, NULL);
        transfer(g, BUF, port, count);
    }
    assert(save_ram_dirty(c));
    assert(save_ram_size(c) == 8 * (page + 1));
    assert(memcmp(save_ram_data(c) + 8 * page, data, 8) == 0);
    transfer(g, port, BUF, 68);
    for (unsigned i = 0; i < 64; ++i)
        assert((GBALoad16(g->cpu, BUF + 8 + 2 * i, NULL) & 1) == ((data[i / 8] >> (7 - i % 8)) & 1));
    save_ram_mark_clean(c);
    assert(!save_ram_dirty(c));
    printf("page=%u bytes=%zu port=%08x write, read, dirty/clean OK\n", page, save_ram_size(c), port);
}

static void fixture(size_t n, const char* type, unsigned bits) {
    const size_t high = HIGH - BASE_CART0;
    uint8_t* image = calloc(n, 1);
    assert(image);
    image[3] = 0xea;
    image[0xb2] = 0x96;
    memcpy(image + 0xac, "QAEE", 4);
    if (n > high) image[high] = 0xbc;
    if (n > high + 1) image[high + 1] = 0xde;
    if (n == 3 * SIZE_CART0) {
        image[PORT - BASE_CART0 - 2] = 0x5a;
        image[PORT - BASE_CART0 - 1] = 0x9e;
        image[n - 1] = 0xaf;
    }
    printf("cart=%zu type=%s\n", n, type);
    ga_core* c = create(NULL);
    assert(c && set_option(c, "gba.saveType", type) == GA_OK);
    assert(load_game(c, image, n) == GA_OK);
    free(image);
    struct GBA* g = c->core->board;
    if (n <= high) {
        check_half(g, HIGH, 1);
        serial_page(c, HIGH, bits);
    } else {
        if (!strcmp(type, "auto")) {
            assert(g->memory.savedata.type == SAVEDATA_AUTODETECT);
            GBAStore16(g->cpu, HIGH, 0, NULL);
            transfer(g, BUF, HIGH + 2, 1);
            printf("off-port writes preserve auto=%d\n", g->memory.savedata.type == SAVEDATA_AUTODETECT);
            failures += g->memory.savedata.type != SAVEDATA_AUTODETECT;
        } else {
            check_half(g, PORT, 1);
            check_half(g, BASE_CART_SRAM - 2, 1);
        }
        serial_page(c, PORT, bits);
        reset(c);
        check_half(g, HIGH, n == high + 1 ? 0xffbc : 0xdebc);
        check_half(g, PORT - 2, n == 3 * SIZE_CART0 ? 0x9e5a : 0xffff);
        if (n == 3 * SIZE_CART0) assert(GBALoad8(g->cpu, BASE_CART_SRAM - 1, NULL) == 0xaf);
    }
    destroy(c);
}

int main(void) {
    setvbuf(stdout, NULL, _IONBF, 0);
    fixture(8u << 20, "eeprom512", 6);
    fixture(80u << 20, "eeprom512", 6);
    fixture((80u << 20) + 1, "eeprom512", 6);
    fixture(96u << 20, "eeprom", 14);
    fixture(96u << 20, "auto", 6);
    printf("failures=%u\n", failures);
    return failures != 0;
}
