/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 *
 * Read-only MP2K Direct Sound renderer. The guest remains responsible for
 * sequencing and allocating notes. Cache descriptions of the music voices
 * (never game PCM queues) and consume one music frame per display tick.
 * Other players are mixed from the CURRENT tick only. No guest writes.
 */
#ifndef GA_MP2K_MUSIC_H
#define GA_MP2K_MUSIC_H

#include <stdbool.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#define GA_MUSIC_LIMIT 16384
#define GA_MUSIC_CHANNELS 12
#define GA_MUSIC_MAGIC 0x68736d53u

struct MusicMemory {
    const uint8_t *ewram, *iwram, *rom;
    size_t size;
    uint32_t dma1, dma2;
};

struct MusicVoice {
    uint32_t wave, cursor;
    uint16_t hz;
    uint8_t left, right;
    bool repeating;
};
struct MusicFrame {
    uint64_t position;
    int count;
    struct MusicVoice notes[GA_MUSIC_CHANNELS];
};
struct MusicPlayer {
    uint32_t song, clock, rateFraction;
    int length, capacity, readAt, loop, speed, steps;
    bool bad, heard;
    struct MusicVoice last[GA_MUSIC_CHANNELS];
    struct MusicFrame *score;
    struct MusicFrame effects[16];
};

static void music_stop(struct MusicPlayer *p) {
    free(p->score);
    memset(p, 0, sizeof(*p));
}
static uint32_t music_u32(const uint8_t *b) {
    return b[0] | (uint32_t)b[1] << 8 | (uint32_t)b[2] << 16 | (uint32_t)b[3] << 24;
}
static const uint8_t *music_ram(const struct MusicMemory *m, uint32_t addr, unsigned len) {
    if (addr & 3u) return NULL;
    if (m->ewram && addr - 0x02000000u <= 0x40000u - len) return m->ewram + (addr - 0x02000000u);
    if (m->iwram && addr - 0x03000000u <= 0x8000u - len) return m->iwram + (addr - 0x03000000u);
    return NULL;
}
static const uint8_t *music_rom(const struct MusicMemory *m, uint32_t addr, unsigned len) {
    uint32_t pos = addr - 0x08000000u;
    if (!m->rom || pos >= m->size || len > m->size - pos) return NULL;
    return m->rom + pos;
}
static const uint8_t *music_driver(const struct MusicMemory *m) {
    /* Standard MP2K DMA source offsets, as in GBAAudioScheduleFifoDma. */
    const uint32_t dma[] = { m->dma1, m->dma2 };
    for (int i = 0; i < 2; ++i) {
        for (int j = 0; j < 2; ++j) {
            const uint8_t *d = music_ram(m, dma[i] - (j ? 0x980u : 0x350u), 0x350);
            if (d && music_u32(d) == GA_MUSIC_MAGIC) return d;
        }
    }
    return NULL;
}

/* Snapshot the sample cursor AFTER this guest frame. Rendering later works
 * backwards from that point, including across a loop boundary. */
static bool music_note(const struct MusicMemory *m, const uint8_t *c, uint32_t rate,
                       struct MusicFrame *out, struct MusicVoice *last) {
    uint32_t wave = music_u32(c + 36);
    const uint8_t *w = music_rom(m, wave, 16);
    uint32_t hz = (c[1] & 8) ? rate : music_u32(c + 32);
    if ((c[1] & 7) || !w || w[0] || w[1] || !hz || hz > 65535) return false;
    uint32_t cursor = music_u32(c + 40) - wave - 16;
    uint32_t size = music_u32(w + 12);
    if (!size || size > m->size - (w - m->rom) - 16 || cursor > size ||
        ((w[3] & 0xc0) && music_u32(w + 8) >= size)) return false;
    /* A loop with a nonzero start must not replay its attack prefix on
     * each wrap. Track that boundary separately for each hardware voice. */
    bool repeating = (w[3] & 0xc0) && cursor >= music_u32(w + 8) && last->wave == wave &&
                     (last->repeating || cursor < last->cursor);
    *last = (struct MusicVoice){wave, cursor, (uint16_t)hz, c[11], c[10], repeating};
    out->notes[out->count++] = *last;
    return true;
}

static bool music_append(struct MusicPlayer *p, const struct MusicFrame *f) {
    if (p->loop >= 0) return true;
    /* Detect a loop by repeated sequencer positions for ALL active tracks
     * across a whole second. Never discard unheard music on overflow. */
    if (p->length >= 300 && p->length % 30 == 0) {
        int end = p->length - 60;
        for (int i = end - 240; i >= 0; --i) {
            if (p->score[i].position != p->score[end].position) continue;
            int k = 1;
            while (k < 60 && p->score[i+k].position == p->score[end+k].position) ++k;
            if (k == 60 && p->score[i].position != p->score[i+59].position) {
                p->loop = i + 60;
                return true;
            }
        }
    }
    if (p->length == GA_MUSIC_LIMIT) return false;
    if (p->length == p->capacity) {
        int cap = p->capacity ? p->capacity * 2 : 256;
        struct MusicFrame *score = realloc(p->score, cap * sizeof(*score));
        if (!score) return false;
        p->score = score;
        p->capacity = cap;
    }
    p->score[p->length++] = *f;
    return true;
}

static bool music_capture(struct MusicPlayer *p, const struct MusicMemory *m) {
    const uint8_t *d = music_driver(m);
    if (!d || !d[6] || d[6] > GA_MUSIC_CHANNELS) return false;
    uint32_t rate = music_u32(d + 20);
    if (rate < 5000 || rate > 48000) return false;
    /* Only the standard player chain with a single unambiguous large
     * principal player at its tail is supported. Do not guess by volume. */
    uint32_t ranges[16], counts[16];
    uint32_t addr = music_u32(d + 36);
    int players = 0, others = 0;
    for (;;) {
        const uint8_t *player = music_ram(m, addr, 64);
        if (!player || music_u32(player + 52) != GA_MUSIC_MAGIC || players == 16 ||
            !player[8] || player[8] > 16) return false;
        ranges[players] = music_u32(player + 44);
        counts[players++] = player[8];
        if (!music_u32(player + 60)) break;
        if (player[8] > others) others = player[8];
        addr = music_u32(player + 60);
    }
    const uint8_t *main = music_ram(m, addr, 64);
    uint32_t song = music_u32(main), clock = music_u32(main + 12), status = music_u32(main + 4);
    const uint8_t *header = music_rom(m, song, 8);
    const uint8_t *tracks = music_ram(m, ranges[players-1], 80u * main[8]);
    if (players < 2 || main[8] < 4 || main[8] <= others || !header || !tracks ||
        header[0] < 2 || header[0] > main[8] || music_u32(header+4) != music_u32(main+48) ||
        !music_rom(m, music_u32(header+4), 12) || !status || status >> main[8]) return false;
    /* PSG channels have independent oscillators. Keep the original mixer
     * whenever a track needs them instead of silently dropping voices. */
    uint32_t cgb = music_u32(d + 28);
    if (cgb) {
        const uint8_t *channels = music_ram(m, cgb, 4 * 64);
        if (!channels) return false;
        for (int i = 0; i < 4; ++i) if (channels[64*i] & 0xc7) return false;
    }
    struct MusicFrame frame = { .position = status };
    for (int i = 0; i < main[8]; ++i) {
        if (!(status & (1u << i))) continue;
        const uint8_t *t = tracks + 80*i;
        uint32_t cmd = music_u32(t+64);
        if (!music_rom(m, cmd, 1)) return false;
        frame.position = frame.position * 1099511628211ull ^ cmd;
        frame.position = frame.position * 1099511628211ull ^ music_u32(t);
        if (t[2] > 3) return false;
        for (int depth = 0; depth < t[2]; ++depth)
            frame.position = frame.position * 1099511628211ull ^ music_u32(t+68+4*depth);
    }
    if (p->song != song || clock < p->clock) {
        p->song = song;
        p->length = p->readAt = 0;
        p->loop = -1;
        p->heard = false;
        memset(p->last, 0, sizeof(p->last));
    }
    p->clock = clock;
    struct MusicFrame *fx = &p->effects[p->steps];
    fx->count = 0;
    for (int i = 0; i < d[6]; ++i) {
        const uint8_t *c = d + 0x50 + 64*i;
        if (!(c[0] & 0xc7) || (!c[10] && !c[11])) { p->last[i].wave = 0; continue; }
        uint32_t track = music_u32(c + 44);
        int owner = -1;
        for (int j = 0; j < players; ++j) {
            uint32_t diff = track - ranges[j];
            if (diff < counts[j] * 80 && diff % 80 == 0) {
                if (owner >= 0) return false;
                owner = j;
            }
        }
        if (owner < 0 || !music_note(m, c, rate, owner == players-1 ? &frame : fx, &p->last[i])) return false;
    }
    if (frame.count) p->heard = true;
    if (!p->heard) return false;
    return music_append(p, &frame);
}

static void music_mix(const struct MusicMemory *m, const struct MusicFrame *frame,
                      int32_t *mix, int samples) {
    for (int i = 0; i < frame->count; ++i) {
        const struct MusicVoice *v = &frame->notes[i];
        const uint8_t *w = music_rom(m, v->wave, 16);
        if (!w) continue;
        uint32_t len = music_u32(w+12), loop = music_u32(w+8);
        if (!len || len > m->size - (w - m->rom) - 16 || v->cursor > len) continue;
        /* Use phase from each guest frame. Resolution is one sample; the
         * driver already applied volume, vibrato, envelope and pan. */
        int64_t phase = (int64_t)v->cursor * 48000;
        int64_t floor = v->repeating ? (int64_t)loop * 48000 : 0;
        for (int j = samples-1; j >= 0; --j) {
            phase -= v->hz;
            if (phase < floor) {
                if (!(w[3] & 0xc0) || loop >= len) break;
                do { phase += (int64_t)(len-loop) * 48000; } while (phase < floor);
            }
            const int sample = (int8_t)w[16 + (phase / 48000)];
            mix[j*2] += sample * v->left;
            mix[j*2+1] += sample * v->right;
        }
    }
}

static void music_begin(struct MusicPlayer *p, int speed) {
    p->speed = speed;
    p->steps = 0;
    p->bad = false;
}
static void music_step(struct MusicPlayer *p, const struct MusicMemory *m) {
    if (p->speed < 1 || p->speed > 16 || p->bad) return;
    if (p->steps >= p->speed || !music_capture(p, m)) p->bad = true;
    ++p->steps;
}
static int music_render(struct MusicPlayer *p, const struct MusicMemory *m, int16_t *audio) {
    if (!p->speed || p->speed > 16 || p->bad || p->steps != p->speed || p->readAt >= p->length) {
        music_stop(p);
        return 0;
    }
    /* 280896 cycles per display tick at 16777216 Hz, 48000 Hz stereo. */
    int32_t mix[804*2] = {0};
    p->rateFraction += 280896u * 375u;
    int frames = (int)(p->rateFraction / 131072u);
    p->rateFraction %= 131072u;
    music_mix(m, &p->score[p->readAt++], mix, frames);
    if (p->readAt == p->length && p->loop >= 0) p->readAt = p->loop;
    for (int i = 0; i < p->speed; ++i) {
        int begin = frames*i / p->speed, end = frames*(i+1) / p->speed;
        music_mix(m, &p->effects[i], mix + begin*2, end-begin);
    }
    for (int i = 0; i < frames*2; ++i) {
        int value = mix[i] / 2;
        audio[i] = value < -32768 ? -32768 : value > 32767 ? 32767 : (int16_t)value;
    }
    p->speed = 0;
    return frames;
}
#endif
