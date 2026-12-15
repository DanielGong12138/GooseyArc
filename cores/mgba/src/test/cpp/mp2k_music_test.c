/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Independent fixture using synthesized guest memory and two original pulses. */
#include "../../main/cpp/mp2k_music.h"
#include <assert.h>
#include <stdio.h>

static uint8_t ram[0x40000], iram[0x8000], rom[0x10000];
enum { RAM = 0x02000000, ROM = 0x08000000 };
static struct MusicMemory mem = { ram, iram, rom, sizeof(rom), RAM + 0x350, RAM + 0x980 };
static struct MusicPlayer player;
static int16_t out[804 * 2];
static uint8_t *mainPlayer = ram + 0x1040, *effectPlayer = ram + 0x1000;
static uint8_t *bg = ram + 0x50, *fx = ram + 0x90;
static void put(uint8_t *ptr, uint32_t value) {
    for (unsigned i = 0; i < 4; ++i) ptr[i] = (uint8_t)(value >> (8*i));
}
static void init(void) {
    put(ram, GA_MUSIC_MAGIC);
    ram[6] = 2;
    put(ram + 20, 13379);
    put(ram + 36, RAM + 0x1000);
    put(effectPlayer + 52, GA_MUSIC_MAGIC);
    effectPlayer[8] = 2;
    put(effectPlayer + 44, RAM + 0x2000);
    put(effectPlayer + 60, RAM + 0x1040);
    put(mainPlayer + 52, GA_MUSIC_MAGIC);
    mainPlayer[8] = 12;
    put(mainPlayer + 44, RAM + 0x3000);
    put(mainPlayer, ROM);
    put(mainPlayer + 48, ROM + 0x200);
    put(mainPlayer + 4, 1);
    put(ram + 0x3040, ROM + 0x300);
    rom[0] = rom[16] = 3;
    put(rom + 4, ROM + 0x200);
    put(rom + 20, ROM + 0x200);
    bg[0] = fx[0] = 1;
    bg[11] = 2;
    put(bg + 32, 48000);
    put(bg + 36, ROM + 0x400);
    put(bg + 40, ROM + 0x410 + 804);
    put(bg + 44, RAM + 0x3000);
    put(rom + 0x40c, 804);
    memset(rom + 0x410, 20, 804);
    put(fx + 32, 48000);
    put(fx + 36, ROM + 0x400);
    put(fx + 40, ROM + 0x410 + 804);
    put(fx + 44, RAM + 0x2000);
}
static int step(int speed, int first) {
    music_begin(&player, speed);
    for (int i = 0; i < speed; ++i) {
        put(mainPlayer + 12, first+i);
        bg[11] = 2 * ((first+i) % 10 + 1);
        fx[10] = i == speed-1 ? 10 : 0;
        music_step(&player, &mem);
    }
    return music_render(&player, &mem, out);
}
int main(void) {
    init();
    int total = 0, frame = 0;
    for (int tick = 0; tick < 180; ++tick) {
        int speed = tick < 60 ? 4 : tick < 120 ? 16 : 1;
        int n = step(speed, frame);
        assert(n == 803 || n == 804);
        total += n;
        for (int i = 0; i < n; ++i) {
            assert(out[i*2] == 20 * (tick%10+1));
            assert(out[i*2+1] == (i >= (speed-1)*n/speed ? 100 : 0));
        }
        frame += speed;
    }
    assert(total == 180LL * 48000 * 280896 / 16777216);
    assert(step(4, frame+1) > 0 && out[0] == 20);
    put(mainPlayer, ROM + 16);
    assert(step(2, frame+7) > 0 && out[0] == 160 && player.readAt == 1);
    /* No hidden overwrites or echoing stale audio if a cart becomes incompatible. */
    put(bg + 44, 0xffffffffu);
    assert(!step(3, frame+10) && !player.score);
    put(bg + 44, RAM + 0x3000);
    put(rom + 0x40c, 0xffffffffu);
    assert(!step(4, frame+14));
    put(rom + 0x40c, 804);
    put(effectPlayer + 60, RAM + 0x1000);
    assert(!step(2, frame+18));
    put(effectPlayer + 60, RAM + 0x1040);
    put(ram + 28, RAM + 0x4000);
    ram[0x4000] = 1;
    assert(!step(4, frame+20));
    ram[0x4000] = 0;
    for (int i = 0; i < 600; ++i) {
        music_begin(&player, 4);
        for (int j = 0; j < 4; ++j) {
            int t = i*4+j;
            put(mainPlayer + 12, t);
            put(ram + 0x3040, ROM + 0x300 + t%240);
            music_step(&player, &mem);
        }
        assert(music_render(&player, &mem, out));
    }
    assert(player.length == 300 && player.loop == 60);
    music_stop(&player);
    /* A repeating sample should never replay its initial transient. */
    rom[0x403] = 0x40;
    put(rom + 0x408, 800);
    memset(rom + 0x410, 0, 800);
    assert(step(1, 100) > 0);
    put(bg + 40, ROM + 0x410 + 801);
    int frames = step(1, 101);
    assert(frames > 0);
    for (int i = 0; i < frames; ++i) assert(out[i*2] == 40);
    music_stop(&player);
    puts("MP2K fixture passed: 4x/16x/1x timing, immediate effects, song changes, fallback and loop");
}
