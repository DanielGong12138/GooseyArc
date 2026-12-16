/* SPDX-License-Identifier: GPL-3.0-only
 * Standalone C test linked against ga_mgba's objects apart from mgba_core.c.
 * Inject failures only into the adapter, not the mGBA library.
 */
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <mgba-util/vfs.h>

static int fail_video, fail_save;
static void* cart_calloc(size_t n, size_t size) {
    if (fail_video && n == 256 * 224) return NULL;
    return calloc(n, size);
}
static struct VFile* cart_save(const void* p, size_t n) {
    if (fail_save && !p && !n) return NULL;
    return VFileMemChunk(p, n);
}

#define calloc cart_calloc
#define VFileMemChunk cart_save
#include "mgba_core.c"
#undef VFileMemChunk
#undef calloc

static uint8_t* fixture(size_t n) {
    uint8_t* p = calloc(n, 1);
    assert(p);
    p[3] = 0xEA;
    p[0xB2] = 0x96;
    memcpy(p + 0xAC, "QAEE", 4);
    for (unsigned i = 0; i < 3 && i * SIZE_CART0 + 0x200 < n; ++i)
        p[i * SIZE_CART0 + 0x200] = 0x41 + i;
    p[n - 1] = 0xB4;
    return p;
}

int main(void) {
    const size_t full = 3 * SIZE_CART0, trimmed = (13u << 20) + 7;
    ga_core* c = create(NULL);
    assert(c && set_option(c, "gba.saveType", "sram") == GA_OK);
    uint8_t* data = fixture(full);
    assert(load_game(c, data, full) == GA_OK);
    free(data);
    struct mCore* previous = c->core;
    struct ARMCore* cpu = ((struct GBA*)previous->board)->cpu;
    GBAStore8(cpu, BASE_CART_SRAM + 0x30, 0x5A, NULL);
    assert(save_ram_dirty(c));
    data = fixture(trimmed);
    fail_video = 1;
    const int video = load_game(c, data, trimmed);
    fail_video = 0;
    const int video_preserved = c->core == previous && c->rom_size == full && save_ram_dirty(c);
    fail_save = 1;
    const int save = load_game(c, data, trimmed);
    fail_save = 0;
    const int save_preserved = c->core == previous && c->rom_size == full && save_ram_dirty(c);
    printf("video OOM result=%d preserved=%d; save OOM result=%d preserved=%d\n",
           video, video_preserved, save, save_preserved);
    fflush(stdout);
    assert(video == GA_ERR_NOMEM && save == GA_ERR_NOMEM && video_preserved && save_preserved);
    assert(GBALoad8(cpu, BASE_CART_SRAM + 0x30, NULL) == 0x5A);
    for (unsigned i = 0; i < 3; ++i)
        assert(GBALoad8(cpu, BASE_CART0 + i * SIZE_CART0 + 0x200, NULL) == 0x41 + i);
    assert(GBALoad8(cpu, BASE_CART0 + full - 1, NULL) == 0xB4);
    assert(state_save(c, NULL, state_size(c)) == GA_ERR_INVALID);
    assert(state_load(c, NULL, state_size(c)) == GA_ERR_INVALID);
    assert(load_game(c, data, trimmed) == GA_OK);
    free(data);
    assert(c->rom_size == trimmed && save_ram_size(c));
    cpu = ((struct GBA*)c->core->board)->cpu;
    assert(GBALoad8(cpu, BASE_CART0 + trimmed - 1, NULL) == 0xB4);
    destroy(c);
    puts("PASS 96 MiB live windows and dirty SRAM, failed swaps, null states, 13 MiB + 7 retry");
}
