/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * FC adapter. The binjnes subset retains its MIT terms. */
#include "ga_core.h"
#include "ga_rom_fd.h"
#include "emulator.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

enum { BATTERY_SIZE = 8192, MAX_ROM = 16 + 512 + 512 * 1024 + 256 * 1024,
       SAMPLE_RATE = 48000, AUDIO_FRAMES = 1024 };

typedef struct FcSnapshot {
    uint32_t magic, version, bytes, cartridge, checksum, bufferi, frequency, reserved;
    S machine;
    FrameBuffer frame;
    float filter[256];
} FcSnapshot;

enum { FC_GAME_GENIE = 12, FC_RAW = 13, CHECK_ONLY = 0x100, SLOTS = 64, LINES = 128 };
typedef struct FcCode {
    uint16_t addr, next;
    uint8_t value, compare;
    bool conditional;
} FcCode;
typedef struct FcSlot {
    bool enabled;
    unsigned count;
    FcCode codes[LINES];
} FcSlot;

struct ga_core {
    ga_callbacks cb;
    Emulator* emu;
    uint8_t* image;
    uint32_t buttons;
    bool failed;
    RGBAFrameBuffer pixels;
    RGBA colors[512];
    int16_t audio[2 * AUDIO_FRAMES];
    uint8_t clean[BATTERY_SIZE];
    FcSnapshot* staging;
    uint32_t cartridge;
    uint32_t crc_table[256];
    FcSlot slots[SLOTS];
    uint16_t by_addr[0x8000], ram_head;
};

#include "fc_cheats.inc"

static const ga_core_info* info(void) {
    static const ga_core_info meta = {
        GA_CORE_ABI_VERSION, "fc", "binjnes", "e2f5871a28ff", "MIT",
        GA_PLATFORM_FC, GA_CAP_SAVESTATE | GA_CAP_SAVE_RAM | GA_CAP_CHEATS | GA_CAP_MEMORY_READ, 0
    };
    return &meta;
}

static void get_av_info(ga_core* c, ga_av_info* out) {
    if (!out) return;
    out->width = SCREEN_WIDTH;
    out->height = SCREEN_HEIGHT;
    out->screens = 1;
    out->fps = c && c->emu ? (double)c->emu->master_ticks_per_second /
                              c->emu->master_ticks_per_frame : 21477272.0 / 357366.0;
    out->sample_rate = SAMPLE_RATE;
}

static unsigned channel(double x) {
    return x < 0 ? 0 : x >= 255 ? 255 : (unsigned)(x + 0.5);
}

/* Original approximate YIQ display model. One entry per hue, brightness
 * and emphasis combination. No external color table or display assets. */
static RGBA color(unsigned index) {
    unsigned hue = index & 15, level = (index >> 4) & 3, emph = index >> 6;
    const double low[] = {0, 0, 68, 166}, high[] = {93, 170, 255, 255};
    double y = (low[level] + high[level]) * 0.5;
    double chroma = (high[level] - low[level]) * 0.57;
    if (!hue || hue >= 13) {
        y = !hue ? high[level] : hue == 13 ? low[level] : 0;
        chroma = 0;
    }
    double angle = (6.3 - hue) * 3.141592653589793 / 6.0;
    double i = chroma * cos(angle), q = chroma * sin(angle);
    double r = y + 0.956 * i + 0.621 * q;
    double g = y - 0.272 * i - 0.647 * q;
    double b = y - 1.106 * i + 1.703 * q;
    if (emph & 1) { g *= 0.8; b *= 0.8; }
    if (emph & 2) { r *= 0.8; b *= 0.8; }
    if (emph & 4) { r *= 0.8; g *= 0.8; }
    return MAKE_RGBA(channel(r), channel(g), channel(b), 255);
}

static void joypad(SystemInput* input, void* user, bool strobe) {
    (void)strobe;
    for (unsigned i = 0; i < 2; ++i) {
        uint32_t b = ((ga_core*)user)->buttons >> (i * 16);
        input->port[i].type = CONTROLLER_JOYPAD;
        input->port[i].joyp = (JoypadInput){
            .A = b & GA_BTN_A, .B = b & GA_BTN_B,
            .start = b & GA_BTN_START, .select = b & GA_BTN_SELECT,
            .up = b & GA_BTN_UP, .down = b & GA_BTN_DOWN,
            .left = b & GA_BTN_LEFT, .right = b & GA_BTN_RIGHT,
        };
    }
}

static uint32_t checksum(const ga_core* c, const void* data, size_t bytes) {
    const uint8_t* p = data;
    uint32_t crc = ~0u;
    while (bytes--) crc = c->crc_table[(crc ^ *p++) & 255] ^ (crc >> 8);
    return ~crc;
}

static ga_core* create(const ga_callbacks* cb) {
    ga_core* c = calloc(1, sizeof(*c));
    if (!c) return NULL;
    if (posix_memalign((void**)&c->staging, 16, sizeof(FcSnapshot))) { free(c); return NULL; }
    for (unsigned k = 0; k < 256; ++k) {
        uint32_t t = k;
        for (unsigned i = 0; i < 8; ++i) t = (t >> 1) ^ ((t & 1) ? 0xedb88320u : 0);
        c->crc_table[k] = t;
    }
    if (cb) c->cb = *cb;
    for (unsigned k = 0; k < 512; ++k) c->colors[k] = color(k);
    return c;
}

static void unload_game(ga_core* c) {
    if (!c) return;
    cheat_clear(c);
    emulator_delete(c->emu);
    c->emu = NULL;
    free(c->image);
    c->image = NULL;
}

static void destroy(ga_core* c) {
    unload_game(c);
    if (c) free(c->staging);
    free(c);
}

/* The emulator retains pointers into the image. Swap only after a new
 * cart has passed validation and its complete machine was allocated. */
static int install(ga_core* c, uint8_t* image, size_t bytes) {
    EmulatorInit config = {
        .rom = {image, bytes}, .audio_frequency = SAMPLE_RATE,
        .audio_frames = AUDIO_FRAMES, .ram_init = RAM_INIT_ZERO
    };
    Emulator* next = emulator_new(&config);
    if (!next) {
        free(image);
        return GA_ERR_INVALID;
    }
    emulator_set_joypad_callback(next, joypad, c);
    unload_game(c);
    c->emu = next;
    c->image = image;
    c->cartridge = checksum(c, image, bytes);
    c->buttons = 0;
    c->failed = false;
    memcpy(c->clean, next->s.c.prg_ram, sizeof(c->clean));
    return GA_OK;
}

static int load_game(ga_core* c, const uint8_t* source, size_t bytes) {
    if (!c || !source || bytes < 16 + 16384 || bytes > MAX_ROM) return GA_ERR_INVALID;
    uint8_t* image = malloc(bytes);
    if (!image) return GA_ERR_NOMEM;
    memcpy(image, source, bytes);
    return install(c, image, bytes);
}

static int load_game_fd(ga_core* c, int fd, uint64_t bytes) {
    if (!c || bytes < 16 + 16384 || bytes > MAX_ROM) return GA_ERR_INVALID;
    uint8_t* image = malloc((size_t)bytes);
    if (!image) return GA_ERR_NOMEM;
    int result = ga_read_rom_fd(fd, image, (size_t)bytes);
    if (result != GA_OK) { free(image); return result; }
    return install(c, image, (size_t)bytes);
}

static void reset(ga_core* c) {
    if (!c || !c->emu) return;
    emulator_set_reset(c->emu, true);
    emulator_set_reset(c->emu, false);
}

static void present(ga_core* c) {
    if (!c->cb.video) return;
    for (size_t i = 0; i < SCREEN_WIDTH * SCREEN_HEIGHT; ++i)
        c->pixels[i] = c->colors[c->emu->frame_buffer[i] & 511u];
    ga_video_frame frame = {c->pixels, SCREEN_WIDTH, SCREEN_HEIGHT, SCREEN_WIDTH * 4, GA_PIXEL_RGBA8888, 0};
    c->cb.video(c->cb.user, &frame);
}

static int run_frame(ga_core* c, const ga_input_state* input) {
    if (!c || !c->emu || c->failed) return GA_ERR_STATE;
    Emulator* e = c->emu;
    c->buttons = input ? input->buttons : 0;
    apply_ram(c);
    EmulatorEvent ev = emulator_run_until(e, emulator_get_ticks(e) + 2 * e->master_ticks_per_frame);
    AudioBuffer* ab = emulator_get_audio_buffer(e);
    unsigned samples = audio_buffer_get_frames(ab);
    if (!(ev & EMULATOR_EVENT_NEW_FRAME) || (ev & EMULATOR_EVENT_INVALID_OPCODE) || samples > AUDIO_FRAMES) {
        c->failed = true;
        return GA_ERR_STATE;
    }
    apply_ram(c);
    present(c);
    if (c->cb.audio && samples) {
        for (unsigned i = 0; i < samples; ++i) {
            float value = ab->data[i];
            int16_t pcm = (int16_t)(fminf(1, fmaxf(-1, value)) * 32767);
            c->audio[i * 2] = c->audio[i * 2 + 1] = pcm;
        }
        c->cb.audio(c->cb.user, c->audio, samples);
    }
    ab->position = ab->data;
    return GA_OK;
}

static size_t save_ram_size(ga_core* c) {
    return c && c->emu && c->emu->ci.has_bat_ram ? BATTERY_SIZE : 0;
}
static const uint8_t* save_ram_data(ga_core* c) {
    return save_ram_size(c) ? c->emu->s.c.prg_ram : NULL;
}
static int save_ram_dirty(ga_core* c) {
    return save_ram_size(c) && c->emu->s.m.prg_ram_updated &&
           memcmp(c->clean, c->emu->s.c.prg_ram, BATTERY_SIZE) != 0;
}
static void save_ram_mark_clean(ga_core* c) {
    if (!save_ram_size(c)) return;
    memcpy(c->clean, c->emu->s.c.prg_ram, BATTERY_SIZE);
    c->emu->s.m.prg_ram_updated = false;
}
static int save_ram_load(ga_core* c, const uint8_t* data, size_t bytes) {
    if (!save_ram_size(c)) return GA_ERR_UNSUPPORTED;
    if (!data || bytes != BATTERY_SIZE) return GA_ERR_INVALID;
    memmove(c->emu->s.c.prg_ram, data, bytes);
    save_ram_mark_clean(c);
    return GA_OK;
}

#include "fc_snapshot.inc"
static int flush_save(ga_core* c) { return GA_ERR_UNSUPPORTED; }
static int memory_read(ga_core* c, uint32_t region, uint32_t offset, void* out, size_t bytes) {
    if (!c || !c->emu) return GA_ERR_STATE;
    size_t limit = region == GA_MEM_WORK_RAM ? sizeof(c->emu->s.c.ram) :
                   region == GA_MEM_SAVE_RAM ? save_ram_size(c) : 0;
    if (!limit) return GA_ERR_UNSUPPORTED;
    if (!out || offset > limit || bytes > limit - offset) return GA_ERR_INVALID;
    const uint8_t* data = region == GA_MEM_WORK_RAM ? c->emu->s.c.ram : c->emu->s.c.prg_ram;
    memcpy(out, data + offset, bytes);
    return GA_OK;
}
static int set_option(ga_core* c, const char* key, const char* value) { return GA_ERR_UNSUPPORTED; }

static const ga_core_api api = {
    GA_CORE_ABI_VERSION, info, create, destroy, load_game, unload_game, reset, get_av_info, run_frame,
    state_size, state_save, state_load,
    save_ram_size, save_ram_data, save_ram_dirty, save_ram_mark_clean, save_ram_load, flush_save,
    cheat_set, cheat_clear, memory_read, set_option,
};
GA_EXPORT const ga_core_api* ga_core_get_api(void) { return &api; }
GA_EXPORT const ga_core_api_v2* ga_core_query_api(uint32_t version, uint32_t size) {
    static const ga_core_api_v2 v2 = { GA_V2_LAYOUT, &api, load_game_fd, NULL, NULL };
    return version == GA_CORE_ABI_V2 && size == sizeof(v2) ? &v2 : NULL;
}
