/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Self-contained NROM test. All guest code and artwork are generated here.
 * Build with the adapter or link against the matching debug libga_fc.so. */
#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>
#include "ga_core.h"

static uint8_t cart[16 + 32768 + 8192];
static size_t make_nrom(unsigned prg, unsigned chr, unsigned flags) {
    memset(cart, 0, sizeof(cart));
    memcpy(cart, "NES\x1a", 4);
    cart[4] = prg;
    cart[5] = chr;
    cart[6] = flags;
    uint8_t* p = cart + 16;
    const uint8_t init[] = {
        0x78, 0xd8,                              /* SEI, CLD */
        0xa9, 1, 0x8d, 0x15, 0x40,              /* Enable pulse channel 1 */
        0xa9, 0xbf, 0x8d, 0, 0x40,              /* Constant volume, duty 1/2 */
        0xa9, 0xfd, 0x8d, 2, 0x40,              /* Period 253 */
        0xa9, 0x08, 0x8d, 3, 0x40,
        0xa9, 0x3f, 0x8d, 6, 0x20,              /* Palette at $3f00 */
        0xa9, 0, 0x8d, 6, 0x20,
        0xa9, 0x21, 0x8d, 7, 0x20,
        0xa9, 0x36, 0x8d, 7, 0x20,
        0xa9, 0, 0x8d, 6, 0x20, 0x8d, 6, 0x20, /* Reset scroll */
        0xa9, 0x0a, 0x8d, 1, 0x20,              /* Enable background */
    };
    const uint8_t poll[] = {
        0x2c, 2, 0x20, 0x10, 0xfb,              /* Wait for next vblank */
        0xa9, 1, 0x8d, 0x16, 0x40,              /* Strobe P1 */
        0xa9, 0, 0x8d, 0x16, 0x40,
        0xa2, 0,                                 /* LDX #0 */
        0xad, 0x16, 0x40, 0x29, 1,              /* Read one button */
        0x9d, 0, 0x60,                           /* Store in battery RAM */
        0xe8, 0xe0, 8, 0xd0, 0xf3,              /* INX, CPX #8, BNE */
        0x4c, sizeof(init), 0x80,
    };
    memcpy(p, init, sizeof(init));
    memcpy(p + sizeof(init), poll, sizeof(poll));
    p[prg * 16384 - 3] = 0x80;                   /* RESET = $8000 */
    if (chr) memset(p + prg * 16384, 0xaa, 8);  /* Stripe tile */
    return 16 + prg * 16384 + chr * 8192;
}

static unsigned frames, samples;
static uint32_t left, right;
static int low, high;
static void video(void* user, const ga_video_frame* frame) {
    assert(user == &frames && frame->screen == 0 && frame->format == GA_PIXEL_RGBA8888);
    assert(frame->width == 256 && frame->height == 240 && frame->pitch_bytes == 1024);
    const uint32_t* pixels = frame->pixels;
    left = pixels[128 * 256 + 128];
    right = pixels[128 * 256 + 129];
    assert((left >> 24) == 255 && (right >> 24) == 255);
    ++frames;
}
static void audio(void* user, const int16_t* data, size_t count) {
    assert(user == &frames && count > 0 && count <= 1024);
    for (size_t i = 0; i < count; ++i) {
        int v = data[i * 2];
        assert(v == data[i * 2 + 1]);
        if (v < low) low = v;
        if (v > high) high = v;
    }
    samples += count;
}

int main(void) {
    const ga_core_api* a = ga_core_get_api();
    const ga_core_api_v2* ext = ga_core_query_api(2, sizeof(*ext));
    assert(ext && ext->base == a && !ga_core_query_api(2, sizeof(*ext) - 1));
    assert(!ga_core_query_api(3, sizeof(*ext)));
    assert(a->info()->platforms == GA_PLATFORM_FC && a->info()->capabilities ==
           (GA_CAP_SAVE_RAM | GA_CAP_SAVESTATE | GA_CAP_CHEATS | GA_CAP_MEMORY_READ));
    assert(!strcmp(a->info()->id, "fc") && !a->info()->is_test_core);
    ga_callbacks cb = { &frames, video, audio };
    ga_core* c = a->create(&cb);
    ga_av_info av = {0};
    a->get_av_info(c, &av);
    assert(av.width == 256 && av.height == 240 && av.screens == 1);
    assert(av.sample_rate == 48000 && av.fps > 60 && av.fps < 60.2);
    assert(a->run_frame(c, NULL) == GA_ERR_STATE && !a->save_ram_size(c));
    size_t n = make_nrom(1, 1, 2);
    assert(a->load_game(c, cart, n) == GA_OK && a->save_ram_size(c) == 8192);
    memset(cart, 0, n);  /* The caller owns the source and can discard it. */
    for (int i = 0; i < 60; ++i) assert(a->run_frame(c, NULL) == GA_OK);
    printf("video=%u rgba=%08x/%08x stereo=%u range=%d..%d\n", frames, left, right, samples, low, high);
    assert(left != right && frames == 60 && samples > 46500 && samples < 48600 && high - low > 1000);
    assert(!a->save_ram_dirty(c));
    static const unsigned pad[] = {GA_BTN_A, GA_BTN_B, GA_BTN_SELECT, GA_BTN_START,
                                   GA_BTN_UP, GA_BTN_DOWN, GA_BTN_LEFT, GA_BTN_RIGHT};
    for (int k = 0; k < 8; ++k) {
        ga_input_state input = {.buttons = pad[k]};
        for (int i = 0; i < 2; ++i) assert(a->run_frame(c, &input) == GA_OK);
        for (int i = 0; i < 8; ++i) assert(a->save_ram_data(c)[i] == (i == k));
        assert(a->save_ram_dirty(c));
        a->save_ram_mark_clean(c);
        assert(!a->save_ram_dirty(c));
    }
    uint8_t battery[8192];
    memcpy(battery, a->save_ram_data(c), sizeof(battery));
    assert(a->save_ram_load(c, battery, sizeof(battery)-1) == GA_ERR_INVALID);
    assert(a->save_ram_load(c, battery, sizeof(battery)+1) == GA_ERR_INVALID);
    n = make_nrom(1, 1, 2);
    assert(a->load_game(c, cart, n-1) == GA_ERR_INVALID && a->load_game(c, cart, n+1) == GA_ERR_INVALID);
    static const uint8_t bad[][2] = {{0,0}, {4,0}, {4,3}, {5,2}, {6,4}, {6,8}, {6,16}, {7,8}, {7,1}, {8,2}, {9,2}, {15,1}};
    for (unsigned i = 0; i < sizeof(bad)/sizeof(*bad); ++i) {
        unsigned off = bad[i][0];
        uint8_t saved = cart[off];
        cart[off] = bad[i][1];
        assert(a->load_game(c, cart, n) == GA_ERR_INVALID);
        cart[off] = saved;
    }
    assert(!memcmp(a->save_ram_data(c), battery, sizeof(battery)));
    /* The guest polls at vblank, just after the new-frame event. */
    for (int i = 0; i < 2; ++i) assert(a->run_frame(c, NULL) == GA_OK);
    assert(a->save_ram_dirty(c) && a->save_ram_data(c)[7] == 0);
    assert(a->state_size(c) && a->state_load(c, cart, n) == GA_ERR_INVALID);
    assert(a->load_game(c, cart, n) == GA_OK);
    battery[8191] = 0x6a;
    assert(a->save_ram_load(c, battery, sizeof(battery)) == GA_OK);
    assert(!a->save_ram_dirty(c) && !memcmp(a->save_ram_data(c), battery, sizeof(battery)));
    a->reset(c);
    for (int f = 0; f < 3; ++f) assert(a->run_frame(c, NULL) == GA_OK);
    assert(a->save_ram_data(c)[8191] == 0x6a);
    for (unsigned prg = 1; prg <= 2; ++prg) for (unsigned chr = 0; chr <= 1; ++chr) {
        n = make_nrom(prg, chr, 1);
        cart[8] = 1;
        assert(a->load_game(c, cart, n) == GA_OK);
        assert(!a->save_ram_size(c) && !a->save_ram_data(c));
        for (int f = 0; f < 4; ++f) assert(a->run_frame(c, NULL) == GA_OK);
        assert((left != right) == !!chr);
    }
    /* Keep the DMC looping during repeated soft resets. */
    const uint8_t dmc[] = {
        0x78, 0xa9, 0x4f, 0x8d, 0x10, 0x40,
        0xa9, 0x10, 0x8d, 0x15, 0x40, 0x4c, 0x0b, 0x80,
    };
    memcpy(cart + 16, dmc, sizeof(dmc));
    assert(a->load_game(c, cart, n) == GA_OK);
    for (int i = 0; i < 24; ++i) {
        assert(a->run_frame(c, NULL) == GA_OK);
        a->reset(c);
    }
    cart[16] = 0x02; /* CPU halt must never terminate the app. */
    assert(a->load_game(c, cart, n) == GA_OK);
    assert(a->run_frame(c, NULL) == GA_ERR_STATE);
    assert(ext->load_game_fd(c, -1, n) == GA_ERR_INVALID);
    n = make_nrom(1, 1, 2);
    FILE* tmp = tmpfile();
    assert(tmp && fwrite(cart, 1, n, tmp) == n && !fflush(tmp));
    assert(ext->load_game_fd(c, fileno(tmp), n-1) == GA_ERR_INVALID);
    assert(ext->load_game_fd(c, fileno(tmp), n) == GA_OK && ftell(tmp) == (long)n);
    fclose(tmp);
    assert(a->run_frame(c, NULL) == GA_OK);
    a->unload_game(c);
    a->destroy(c);
    puts("FC NROM PASS: 4 PRG/CHR pairs, pad x8, SRAM, reset, rejection, CPU halt, ABI v2 FD");
}
