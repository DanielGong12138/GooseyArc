/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Fixed-size FC saves support the host's rewind ring, preview and slot manager.
 * Bump VERSION for any incompatible machine, timing or layout change. */
enum { FC_MAGIC = 0x31434647u, FC_VERSION = 1 };

static size_t state_size(ga_core* c) {
    return c && c->emu ? sizeof(FcSnapshot) : 0;
}

static uint32_t snapshot_crc(const ga_core* c, const FcSnapshot* s) {
    size_t begin = offsetof(FcSnapshot, bufferi);
    return checksum(c, (const uint8_t*)s + begin, sizeof(*s) - begin);
}

static int state_save(ga_core* c, void* out, size_t bytes) {
    if (!c || !c->emu || c->failed) return GA_ERR_STATE;
    if (!out || bytes != sizeof(FcSnapshot)) return GA_ERR_INVALID;
    const Emulator* e = c->emu;
    FcSnapshot* s = c->staging;
    memset(s, 0, sizeof(*s));
    s->magic = FC_MAGIC;
    s->version = FC_VERSION;
    s->bytes = sizeof(*s);
    s->cartridge = c->cartridge;
    s->bufferi = e->audio_buffer.bufferi;
    s->frequency = e->audio_buffer.freq_counter;
    memcpy(s->filter, e->audio_buffer.buffer, sizeof(s->filter));
    memcpy(&s->machine, &e->s, sizeof(s->machine));
    memcpy(s->frame, e->frame_buffer, sizeof(s->frame));
    s->checksum = snapshot_crc(c, s);
    memcpy(out, s, sizeof(*s));
    return GA_OK;
}

static int state_load(ga_core* c, const void* in, size_t bytes) {
    if (!c || !c->emu) return GA_ERR_STATE;
    if (!in || bytes != sizeof(FcSnapshot)) return GA_ERR_INVALID;
    Emulator* e = c->emu;
    FcSnapshot* s = c->staging;
    memcpy(s, in, sizeof(*s)); /* JNI / compressed buffers may not be aligned. */
    if (s->magic != FC_MAGIC || s->version != FC_VERSION || s->bytes != sizeof(*s) ||
        s->cartridge != c->cartridge || s->checksum != snapshot_crc(c, s) ||
        s->bufferi >= 128 || s->frequency >= e->cpu_ticks_per_second ||
        s->reserved || !emulator_restore_frame(e, &s->machine)) return GA_ERR_INVALID;
    e->audio_buffer.bufferi = (int)s->bufferi;
    e->audio_buffer.freq_counter = s->frequency;
    memcpy(e->audio_buffer.buffer, s->filter, sizeof(s->filter));
    e->audio_buffer.position = e->audio_buffer.data;
    memcpy(e->frame_buffer, s->frame, sizeof(s->frame));
    e->s.m.prg_ram_updated = e->ci.has_bat_ram &&
                             memcmp(c->clean, e->s.c.prg_ram, BATTERY_SIZE) != 0;
    c->failed = false;
    present(c);
    return GA_OK;
}
