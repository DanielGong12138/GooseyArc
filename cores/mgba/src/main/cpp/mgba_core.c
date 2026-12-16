/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 *
 * GooseyArc adapter for the mGBA core (mGBA 0.10.5, MPL-2.0, see third_party/mgba/UPSTREAM.md).
 * Implements the GooseyArc core ABI (engine/abi/include/ga_core.h) on top of mGBA's public mCore API.
 * Written for GooseyArc from mGBA's public headers; no code from any other frontend is used.
 *
 * Phase 1 / 2 scope (owner request 2026-12-01): ROM loading, video, audio, buttons, pause / resume driven by
 * the host, in-game save RAM, save states and memory reads.
 * M-2 (D-123 §11): GBA save type choice through set_option("gba.saveType", ...), no ABI change.
 * D-126: cartridge motion sensors (GBA tilt / gyro cartridges, GB MBC7) through mGBA's mRotationSource, fed from
 * ga_input_state accel_* / gyro_z (GA_CAP_MOTION); the game's sensors are reported in ga_av_info.sensors.
 */
#include "ga_core.h"
#include "ga_rom_fd.h"
#include "mp2k_music.h"

#include <mgba/core/blip_buf.h>
#include <mgba/core/cheats.h>
#include <mgba/core/core.h>
#include <mgba/core/log.h>
#include <mgba/core/version.h>
#include <mgba/gb/core.h>
#include <mgba/internal/gb/cheats.h>
#include <mgba/internal/gba/cheats.h>
#include "gba_actions.h"
#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/savedata.h>
#include <mgba/internal/gba/cart/gpio.h>
#include <mgba/internal/gb/gb.h>
#include <math.h>
#include <mgba-util/vfs.h>
#include <mgba-util/crc32.h>

#include <android/log.h>
#include <stdlib.h>
#include <string.h>

#define LOG_TAG "GaMgba"
#define OUT_RATE 48000
#define AUDIO_CHUNK 1024

/* Stable cheat_set format numbers, shared with CheatFormat. */
#define GA_MGBA_CHEATS 64
#define GA_MGBA_CHEAT_GBA_RAW 1      /* "AAAAAAAA:VV" / ":VVVV" / ":VVVVVVVV", GBA work RAM only (mGBA's VBA parser) */
#define GA_MGBA_CHEAT_GB_GAMESHARK 2 /* "01VVAAAA", GB / GBC work RAM C000-DFFF only */

struct ga_core {
    ga_callbacks cb;
    struct mCore* core;
    color_t* video;
    unsigned width, height;    /* current picture size */
    unsigned stride;           /* buffer row length in pixels (largest picture the core can produce) */
    uint8_t* rom;              /* owned copy of the ROM handed to mGBA */
    size_t rom_size;
    uint8_t* save_copy;        /* this instance owns its save_ram_data view until unload */
    struct VFile* save_vf;     /* in-memory save file attached to the core */
    uint32_t save_crc_clean;   /* checksum of the save RAM when it was last marked clean */
    int16_t audio[AUDIO_CHUNK * 2];
    struct MusicPlayer music;
    uint32_t platform;
    int save_type;             /* GBA save type from set_option (enum SavedataType); SAVEDATA_AUTODETECT = mGBA decides */
    struct mCheatSet* cheats[GA_MGBA_CHEATS]; /* one mGBA cheat set per host cheat index (owned by the core's cheat device) */
    /* D-126: the cartridge motion sensors read the last frame's input through this source */
    struct ga_rumble { struct mRumble device; int active, pulse; } rumble;
    struct ga_rotation { struct mRotationSource d; ga_core* c; } rotation;
    int32_t tilt_x, tilt_y, gyro_z; /* in mGBA's mRotationSource units (see motion_from_input) */
    int cart_rtc;                  /* ROM-specific, never inherited by the next cartridge */
    int extra_hw;                   /* HW_TILT / HW_GYRO from set_option("gba.hardware"), applied after every reset */
    int host_motion;                /* the host passes the D-126 input fields (set_option GA_OPT_HOST_MOTION) */
};

/* ---- logging: warnings and errors go to logcat, the rest is dropped ---- */
static void ga_log(struct mLogger* logger, int category, enum mLogLevel level, const char* format, va_list args) {
    (void) logger;
    if (!(level & (mLOG_ERROR | mLOG_FATAL | mLOG_WARN))) return;
    char buf[256];
    vsnprintf(buf, sizeof(buf), format, args);
    __android_log_print(level & (mLOG_ERROR | mLOG_FATAL) ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, LOG_TAG, "%s: %s", mLogCategoryName(category), buf);
}
static struct mLogger g_logger = { .log = ga_log, .filter = NULL };

static const ga_core_info k_info = {
    GA_CORE_ABI_VERSION,
    "mgba",
    "mGBA",
    "0.10.5",
    "MPL-2.0",
    GA_PLATFORM_GB | GA_PLATFORM_GBC | GA_PLATFORM_GBA | GA_PLATFORM_GBA_EXT,
    GA_CAP_SAVESTATE | GA_CAP_SAVE_RAM | GA_CAP_MEMORY_READ | GA_CAP_CHEATS | GA_CAP_MOTION,
    0,
};

static const ga_core_info* info(void) { return &k_info; }

/* ---- D-126: cartridge motion sensors ----
 * mGBA reads int32 values from an mRotationSource: a GBA tilt cartridge uses 0x3A0 - (tiltX >> 22), a GB MBC7 cartridge
 * 0x81D0 - (tiltX >> 21), a GBA gyro cartridge (gyroZ >> 21) + 0x700. The scale and signs are the ones mGBA's own
 * libretro frontend uses for a phone's sensors (mGBA 0.10 src/platform/libretro/libretro.c: tiltX = accelX[m/s²] *
 * -2e8, tiltY = accelY * 2e8, gyroZ = gyroZ[rad/s] * -5.5e8), so games feel as they do there. Not compared with a real
 * cartridge (none is available to the project). No reading: zero (resting), as there. */
static int32_t clamp_i32(double v) { return v > 2147483647.0 ? 2147483647 : v < -2147483648.0 ? (int32_t) -2147483647 - 1 : (int32_t) v; }

static void motion_from_input(ga_core* c, const ga_input_state* in) {
    if (!in || !c->host_motion || !in->motion_valid) { c->tilt_x = c->tilt_y = c->gyro_z = 0; return; }
    const double mps2 = 9.80665 / 1000.0;           /* milli-g -> m/s² */
    const double rads = 3.14159265358979323846 / 180000.0; /* milli-degrees per second -> rad/s */
    c->tilt_x = clamp_i32(in->accel_x * mps2 * -2e8);
    c->tilt_y = clamp_i32(in->accel_y * mps2 * 2e8);
    c->gyro_z = clamp_i32(in->gyro_z * rads * -5.5e8);
}

/* Latch an actual cartridge rising edge until the host consumes it, including sub-frame pulses. */
static void cart_rumble(struct mRumble* device, int enable) {
    struct ga_rumble* r = (struct ga_rumble*) device;
    if (enable && !r->active) r->pulse = 1;
    r->active = !!enable;
}

static int ga_mgba_take_rumble(ga_core* c) {
    int pulse = c->rumble.pulse;
    c->rumble.pulse = 0;
    return pulse;
}

static int32_t rot_tilt_x(struct mRotationSource* s) { return ((struct ga_rotation*) s)->c->tilt_x; }
static int32_t rot_tilt_y(struct mRotationSource* s) { return ((struct ga_rotation*) s)->c->tilt_y; }
static int32_t rot_gyro_z(struct mRotationSource* s) { return ((struct ga_rotation*) s)->c->gyro_z; }

/* Some GBA derivatives keep a non-RTC game ID or replace the original ID
 * and header string entirely. Detect their clock separately from flash type.
 * Never force a save size, change a ROM header, or replace a known sensor. */
static int cart_uses_rtc(const uint8_t* rom, size_t len) {
    if (len < 0xCA) return 0;
    const uint8_t* id = rom + 0xAC;
    if (!memcmp(id, "BPR", 3) || !memcmp(id, "BPG", 3) || !memcmp(id, "BPE", 3) ||
        !memcmp(id, "AXV", 3) || !memcmp(id, "AXP", 3)) return 1;
    const uint8_t* p = rom;
    const uint8_t* end = rom + len;
    while ((size_t)(end - p) >= 8) {
        p = memchr(p, 'S', (size_t)(end - p) - 7);
        if (!p) break;
        if (!memcmp(p, "SIIRTC_V", 8)) return 1;
        ++p;
    }
    return 0;
}

static void attach_cart_clock(ga_core* c, struct mCore* core) {
    if (!c->cart_rtc || c->extra_hw || core->platform(core) != mPLATFORM_GBA) return;
    struct GBA* gba = core->board;
    if (gba->memory.hw.devices & ~(HW_GB_PLAYER_DETECTION | HW_GB_PLAYER)) return;
    GBAHardwareInitRTC(&gba->memory.hw);
}

/* set_option("gba.hardware") for self-made test programs / homebrew without a known game code: mGBA otherwise only
 * adds tilt / gyro hardware for the game codes in its own override table. */
static void apply_extra_hw(ga_core* c, struct mCore* core) {
    if (!core || core->platform(core) != mPLATFORM_GBA) return;
    attach_cart_clock(c, core);
    if (!c->extra_hw) return;
    struct GBA* gba = core->board;
    if (c->extra_hw & HW_TILT) GBAHardwareInitTilt(&gba->memory.hw);
    if (c->extra_hw & HW_GYRO) GBAHardwareInitGyro(&gba->memory.hw);
}

static uint32_t game_sensors(ga_core* c) {
    if (!c->core) return 0;
    if (c->platform == mPLATFORM_GBA) {
        int d = ((struct GBA*) c->core->board)->memory.hw.devices;
        return ((d & HW_TILT) ? GA_SENSOR_ACCEL : 0) | ((d & HW_GYRO) ? GA_SENSOR_GYRO : 0);
    }
    if (c->platform == mPLATFORM_GB) return ((struct GB*) c->core->board)->memory.mbcType == GB_MBC7 ? GA_SENSOR_ACCEL : 0;
    return 0;
}

static ga_core* create(const ga_callbacks* callbacks) {
    ga_core* c = calloc(1, sizeof(ga_core));
    if (!c) return NULL;
    if (callbacks) c->cb = *callbacks;
    c->save_type = SAVEDATA_AUTODETECT;
    c->rotation.c = c;
    c->rotation.d.readTiltX = rot_tilt_x;
    c->rotation.d.readTiltY = rot_tilt_y;
    c->rotation.d.readGyroZ = rot_gyro_z;
    mLogSetDefaultLogger(&g_logger);
    return c;
}

static void unload_game(ga_core* c) {
    if (!c) return;
    music_stop(&c->music);
    /* the cheat sets belong to the core's cheat device, which the core frees on deinit */
    memset(c->cheats, 0, sizeof(c->cheats));
    if (c->core) {
        c->core->unloadROM(c->core);
        mCoreConfigDeinit(&c->core->config);
        c->core->deinit(c->core);
        c->core = NULL;
    }
    /* the save VFile is closed by the core when it unloads */
    c->save_vf = NULL;
    free(c->save_copy); c->save_copy = NULL;
    free(c->video); c->video = NULL;
    free(c->rom); c->rom = NULL; c->rom_size = 0;
}

static void destroy(ga_core* c) {
    if (!c) return;
    unload_game(c);
    free(c);
}

static uint32_t save_crc(ga_core* c) {
    if (!c->save_vf) return 0;
    ssize_t size = c->save_vf->size(c->save_vf);
    if (size <= 0) return 0;
    void* p = c->save_vf->map(c->save_vf, (size_t) size, MAP_READ);
    if (!p) return 0;
    uint32_t h = 2166136261u;  /* FNV-1a, only used to notice changes */
    for (ssize_t i = 0; i < size; ++i) h = (h ^ ((const uint8_t*) p)[i]) * 16777619u;
    c->save_vf->unmap(c->save_vf, p, (size_t) size);
    return h;
}

static int gb_header_ok(const uint8_t* d, size_t size) {
    if (size < 0x150 || size > (8u << 20)) return 0;
    uint8_t x = 0;
    for (size_t i = 0x134; i <= 0x14C; ++i) x = (uint8_t) (x - d[i] - 1);
    return x == d[0x14D];
}

/* Align backing memory only. File identity and all file reads use the real extent.
 * A trimmed GB image needs complete 16 KiB switchable banks and both boot banks. */
static size_t rom_capacity(size_t size) {
    if (size > SIZE_CART0) return size > 2 * SIZE_CART0 ? 3 * SIZE_CART0 : 2 * SIZE_CART0;
    if (size > (8u << 20)) return size;
    return size < 0x8000 ? 0x8000 : (size + 0x3FFF) & ~(size_t)0x3FFF;
}

static int install_rom(ga_core* c, uint8_t* data, size_t size) {
    if (size < rom_capacity(size)) memset(data + size, 0xFF, rom_capacity(size) - size);
    struct VFile* rom = VFileFromConstMemory(data, size);
    if (!rom) { free(data); return GA_ERR_NOMEM; }
    /* mGBA reserves game codes starting in M for a 26-bit Matrix mapper. */
    if ((size > (8u << 20) && !GBAIsROM(rom)) || (size > 2 * SIZE_CART0 && data[0xAC] == 'M')) {
        rom->close(rom);
        free(data);
        return GA_ERR_INVALID;
    }
    struct mCore* core = mCoreFindVF(rom);
    /* mGBA recognises a GB ROM by the logo bitmap at 0x104. Self-made test programs and homebrew without that
     * logo are accepted when the cartridge header checksum (0x134..0x14C -> 0x14D) is valid. */
    if (!core && gb_header_ok(data, size)) core = GBCoreCreate();
    if (!core) { rom->close(rom); free(data); return GA_ERR_INVALID; }
    if (!core->init(core)) { rom->close(rom); free(data); return GA_ERR_STATE; }
    mCoreInitConfig(core, NULL);
    /* no BIOS file: mGBA's built-in HLE BIOS for GBA, no boot ROM for GB (no Nintendo BIOS is used) */
    core->opts.useBios = false;
    core->opts.skipBios = true;
    core->opts.audioBuffers = AUDIO_CHUNK;
    mCoreConfigSetDefaultIntValue(&core->config, "useBios", 0);
    mCoreConfigSetDefaultIntValue(&core->config, "skipBios", 1);
    /* mGBA's frontends default the volume to 0x100; without it every sample is silent */
    mCoreConfigSetDefaultIntValue(&core->config, "volume", 0x100);
    core->opts.volume = 0x100;
    /* no Super Game Boy border: the picture is the GB screen itself */
    mCoreConfigSetDefaultIntValue(&core->config, "sgb.borders", 0);
    mCoreLoadConfig(core);
    /* Stage the replacement before touching the live cart or its dirty save.
     * 256 x 224 is the largest frame, including an SGB border. */
    const unsigned stride = 256;
    color_t* video = calloc((size_t) stride * 224, BYTES_PER_PIXEL);
    struct VFile* save = video ? VFileMemChunk(NULL, 0) : NULL;
    if (!save) {
        mCoreConfigDeinit(&core->config);
        core->deinit(core);
        rom->close(rom);
        free(video);
        free(data);
        return GA_ERR_NOMEM;
    }
    core->setVideoBuffer(core, video, stride);
    core->setAudioBufferSize(core, AUDIO_CHUNK);
    const bool loaded = core->loadROM(core, rom);
    if (!loaded || !core->loadSave(core, save)) {
        /* GBLoadROM retains vf on a map failure. GBALoadROM releases ownership. */
        if (!loaded && core->platform(core) == mPLATFORM_GBA) rom->close(rom);
        save->close(save);
        core->unloadROM(core);
        mCoreConfigDeinit(&core->config);
        core->deinit(core);
        free(video);
        free(data);
        return GA_ERR_INVALID;
    }
    unload_game(c);
    c->rom = data;
    c->rom_size = size;
    c->stride = stride;
    c->video = video;
    c->save_vf = save;
    c->platform = core->platform(core);
    if (c->platform == mPLATFORM_GBA && size > SIZE_CART0 && data[0xAC] != 'M') {
        struct GBA* gba = core->board;
        /* The upstream mapping owns only WS0. The other windows borrow our
         * padded allocation until unload_game deinitializes the entire core. */
        gba->memory.linearRom[0] = (uint32_t*)(data + SIZE_CART0);
        if (size > 2 * SIZE_CART0) gba->memory.linearRom[1] = (uint32_t*)(data + 2 * SIZE_CART0);
        gba->memory.linearWs2High = size > BASE_CART2_EX - BASE_CART0;
        gba->romCrc32 = crc32(gba->romCrc32, data + SIZE_CART0, size - SIZE_CART0);
    }
    c->cart_rtc = c->platform == mPLATFORM_GBA && cart_uses_rtc(data, size);
    /* a chosen GBA save type replaces mGBA's detection; loadSave keeps it afterwards (GBALoadSave) */
    if (c->platform == mPLATFORM_GBA && c->save_type != SAVEDATA_AUTODETECT)
        GBASavedataForceType(&((struct GBA*) core->board)->memory.savedata, (enum SavedataType) c->save_type);
    c->rumble.device.setRumble = cart_rumble;
    c->rumble.active = c->rumble.pulse = 0;
    core->setPeripheral(core, mPERIPH_RUMBLE, &c->rumble.device);
    core->setPeripheral(core, mPERIPH_ROTATION, &c->rotation.d);
    core->reset(core);
    apply_extra_hw(c, core);
    core->desiredVideoDimensions(core, &c->width, &c->height);
    double clock = core->frequency(core);
    blip_set_rates(core->getAudioChannel(core, 0), clock, OUT_RATE);
    blip_set_rates(core->getAudioChannel(core, 1), clock, OUT_RATE);
    c->core = core;
    c->save_crc_clean = save_crc(c);
    return GA_OK;
}

static void reset(ga_core* c) { if (c && c->core) { music_stop(&c->music); c->core->reset(c->core); apply_extra_hw(c, c->core); } }

static void get_av_info(ga_core* c, ga_av_info* out) {
    if (!out) return;
    /* D-127 ABI audit: a host built before D-126 passes the 32-byte ga_av_info (no `sensors`). Only that part is cleared
     * and filled; the appended field is written only for a host that declared the D-126 layout (GA_OPT_HOST_MOTION). */
    memset(out, 0, offsetof(ga_av_info, sensors));
    out->screens = 1;
    out->sample_rate = OUT_RATE;
    if (!c || !c->core) { out->width = 240; out->height = 160; out->fps = 59.7275; return; }
    out->width = c->width;
    out->height = c->height;
    out->fps = (double) c->core->frequency(c->core) / (double) c->core->frameCycles(c->core);
    if (c->host_motion) out->sensors = game_sensors(c);
}

static void emit_video(ga_core* c) {
    if (!c->cb.video) return;
    /* mGBA 32-bit colour: bytes R, G, B, X. The host expects RGBA, so the X byte is made opaque. */
    for (unsigned y = 0; y < c->height; ++y) {
        uint8_t* row = (uint8_t*) (c->video + (size_t) y * c->stride);
        for (unsigned x = 0; x < c->width; ++x) row[x * 4 + 3] = 0xFF;
    }
    ga_video_frame f = { c->video, c->width, c->height, c->stride * BYTES_PER_PIXEL, GA_PIXEL_RGBA8888, 0 };
    c->cb.video(c->cb.user, &f);
}

static void emit_audio(ga_core* c) {
    blip_t* l = c->core->getAudioChannel(c->core, 0);
    blip_t* r = c->core->getAudioChannel(c->core, 1);
    for (;;) {
        int avail = blip_samples_avail(l);
        if (avail <= 0) break;
        if (avail > AUDIO_CHUNK) avail = AUDIO_CHUNK;
        blip_read_samples(l, c->audio, avail, 1);
        blip_read_samples(r, c->audio + 1, avail, 1);
        if (c->cb.audio) c->cb.audio(c->cb.user, c->audio, (size_t) avail);
    }
}

static struct MusicMemory music_memory(ga_core* c) {
    struct GBAMemory* mem = &((struct GBA*) c->core->board)->memory;
    return (struct MusicMemory){ (const uint8_t*)mem->wram, (const uint8_t*)mem->iwram,
        c->rom, c->rom_size, mem->dma[1].source, mem->dma[2].source };
}

static int run_frame(ga_core* c, const ga_input_state* in) {
    if (!c || !c->core) return GA_ERR_STATE;
    /* GA_BTN_* bits 0..9 use the same order as mGBA's keys (A B Select Start Right Left Up Down R L) */
    uint32_t keys = in ? (in->buttons & 0x3FFu) : 0;
    c->core->setKeys(c->core, keys);
    motion_from_input(c, in);
    c->core->runFrame(c->core);
    if (c->music.speed && c->platform == mPLATFORM_GBA) {
        struct MusicMemory mem = music_memory(c);
        music_step(&c->music, &mem);
    }
    emit_video(c);
    emit_audio(c);
    return GA_OK;
}

static size_t state_size(ga_core* c) { return c && c->core ? c->core->stateSize(c->core) : 0; }

static int state_save(ga_core* c, void* buffer, size_t size) {
    if (!c || !c->core) return GA_ERR_STATE;
    if (!buffer || size < c->core->stateSize(c->core)) return GA_ERR_INVALID;
    return c->core->saveState(c->core, buffer) ? GA_OK : GA_ERR_IO;
}

static int state_load(ga_core* c, const void* buffer, size_t size) {
    if (!c || !c->core) return GA_ERR_STATE;
    if (!buffer || size < c->core->stateSize(c->core)) return GA_ERR_INVALID;
    music_stop(&c->music);
    if (!c->core->loadState(c->core, buffer)) return GA_ERR_INVALID;
    attach_cart_clock(c, c->core); /* old states can restore HW_NONE */
    return GA_OK;
}

static size_t save_ram_size(ga_core* c) {
    if (!c || !c->save_vf) return 0;
    ssize_t s = c->save_vf->size(c->save_vf);
    return s > 0 ? (size_t) s : 0;
}

/* Valid until the next call into the core. */
static const uint8_t* save_ram_data(ga_core* c) {
    size_t size = save_ram_size(c);
    if (!size) return NULL;
    uint8_t* copy = realloc(c->save_copy, size);
    if (!copy) return NULL;
    c->save_copy = copy;
    c->save_vf->seek(c->save_vf, 0, SEEK_SET);
    if (c->save_vf->read(c->save_vf, copy, size) != (ssize_t) size) return NULL;
    return copy;
}

static int save_ram_dirty(ga_core* c) { return c && c->save_vf && save_crc(c) != c->save_crc_clean; }

static void save_ram_mark_clean(ga_core* c) { if (c) c->save_crc_clean = save_crc(c); }

static int save_ram_load(ga_core* c, const uint8_t* data, size_t size) {
    if (!c || !c->core || !data) return GA_ERR_STATE;
    struct VFile* vf = VFileMemChunk(data, size);
    if (!vf) return GA_ERR_NOMEM;
    if (!c->core->loadSave(c->core, vf)) { vf->close(vf); return GA_ERR_INVALID; }
    c->save_vf = vf;
    music_stop(&c->music);
    c->core->reset(c->core);
    apply_extra_hw(c, c->core);
    c->save_crc_clean = save_crc(c);
    return GA_OK;
}

static int flush_save(ga_core* c) { (void) c; return GA_ERR_UNSUPPORTED; }

/* Strict check of one line of a supported format (the parsers of mGBA accept more than is verified here). */
static int simple_line(struct mCheatSet* set, const char* l, size_t n, uint32_t fmt) {
    if (fmt == GA_MGBA_CHEAT_GBA_RAW) return ga_raw_line(set, l);
    if (fmt == GA_MGBA_CHEAT_GB_GAMESHARK) {
        if (n != 8) return 0;
        for (size_t i = 0; i < n; ++i) if (hexval(l[i]) < 0) return 0;
        if (l[0] != '0' || l[1] != '1') return 0;
        uint32_t a = (uint32_t) (hexval(l[6]) << 12 | hexval(l[7]) << 8 | hexval(l[4]) << 4 | hexval(l[5]));
        return a >= 0xC000u && a <= 0xDFFFu && mCheatAddLine(set, l, GB_CHEAT_GAMESHARK);
    }
    return 0;
}

static int simple_cheat(struct mCheatDevice* dev, const char* code, uint32_t fmt, struct mCheatSet** result) {
    struct mCheatSet* set = dev->createSet(dev, NULL);
    if (!set) return GA_ERR_NOMEM;
    char line[32];
    int lines = 0;
    const char* p = code;
    while (*p) {
        const char* q = strchr(p, '\n');
        size_t n = q ? (size_t) (q - p) : strlen(p);
        while (n && (p[n - 1] == '\r' || p[n - 1] == ' ')) --n;
        while (n && *p == ' ') { ++p; --n; }
        if (n) {
            if (n >= sizeof(line)) { mCheatSetDeinit(set); return GA_ERR_INVALID; }
            memcpy(line, p, n); line[n] = 0;
            if (!simple_line(set, line, n, fmt)) { mCheatSetDeinit(set); return GA_ERR_INVALID; }
            ++lines;
        }
        if (!q) break;
        p = q + 1;
    }
    if (!lines) { mCheatSetDeinit(set); return GA_ERR_INVALID; }
    *result = set;
    return GA_OK;
}

/* Parsing and validation finish before any live slot can change. */
static int cheat_set(ga_core* c, uint32_t i, int e, const char* code, uint32_t fmt) {
    if (!c || !c->core) return GA_ERR_STATE;
    if (i >= GA_MGBA_CHEATS) return GA_ERR_INVALID;
    struct mCheatDevice* dev = c->core->cheatDevice(c->core);
    if (!dev) return GA_ERR_UNSUPPORTED;
    const bool check = (fmt & GA_CHEAT_CHECK) != 0;
    fmt &= ~GA_CHEAT_CHECK;
    if (!code) {
        if (check) return GA_ERR_INVALID;
        if (c->cheats[i]) { mCheatRemoveSet(dev, c->cheats[i]); mCheatSetDeinit(c->cheats[i]); c->cheats[i] = NULL; }
        return GA_OK;
    }
    struct mCheatSet* set = NULL;
    if (fmt >= GA_GBA_CB && fmt <= GA_GBA_V3 && c->platform == mPLATFORM_GBA) {
        set = ga_gba_actions(dev, code, fmt);
        if (!set) return GA_ERR_INVALID;
    } else if ((fmt == GA_MGBA_CHEAT_GBA_RAW && c->platform == mPLATFORM_GBA) ||
               (fmt == GA_MGBA_CHEAT_GB_GAMESHARK && c->platform == mPLATFORM_GB)) {
        int rc = simple_cheat(dev, code, fmt, &set);
        if (rc != GA_OK) return rc;
    } else return GA_ERR_UNSUPPORTED;
    if (check) {
        mCheatSetDeinit(set);
        return GA_OK;
    }
    set->enabled = e != 0;
    if (c->cheats[i]) { mCheatRemoveSet(dev, c->cheats[i]); mCheatSetDeinit(c->cheats[i]); }
    mCheatAddSet(dev, set);
    c->cheats[i] = set;
    return GA_OK;
}

static void cheat_clear(ga_core* c) {
    if (!c || !c->core) return;
    struct mCheatDevice* dev = c->core->cheatDevice(c->core);
    if (dev) mCheatDeviceClear(dev);
    memset(c->cheats, 0, sizeof(c->cheats));
}

static int memory_read(ga_core* c, uint32_t region, uint32_t offset, void* out, size_t length) {
    if (!c || !c->core || !out) return GA_ERR_STATE;
    uint32_t base, limit;
    if (c->platform == mPLATFORM_GBA) {
        if (region == GA_MEM_WORK_RAM) { base = 0x02000000u; limit = 0x40000u; }
        else if (region == GA_MEM_WORK_RAM_2) { base = 0x03000000u; limit = 0x8000u; }
        else return GA_ERR_UNSUPPORTED;
    } else {
        if (region == GA_MEM_WORK_RAM) { base = 0xC000u; limit = 0x2000u; }
        else if (region == GA_MEM_WORK_RAM_2) { base = 0xFF80u; limit = 0x7Fu; }
        else return GA_ERR_UNSUPPORTED;
    }
    if (offset > limit || length > limit - offset) return GA_ERR_INVALID;
    uint8_t* o = out;
    for (size_t i = 0; i < length; ++i) o[i] = (uint8_t) c->core->rawRead8(c->core, base + offset + (uint32_t) i, -1);
    return GA_OK;
}

/* Options (ABI unchanged; keys are documented in docs/dev-log/acceleration/REALCORE_ADAPTER_MATRIX.md):
 *   gba.saveType = auto | none | sram | sram512 | flash512 | flash1m | eeprom | eeprom512
 * Set it before load_game. Set while a GBA game runs, it switches the type at once (the save memory is set up again for
 * the new type). GB / GBC games ignore it. */
static int set_option(ga_core* c, const char* key, const char* value) {
    if (!c || !key || !value) return GA_ERR_INVALID;
    if (strcmp(key, "gba.musicBatch") == 0) {
        if (!c->core || c->platform != mPLATFORM_GBA || !c->cb.audio) return GA_ERR_UNSUPPORTED;
        if (strcmp(value, "stop") == 0) { music_stop(&c->music); return GA_OK; }
        if (strcmp(value, "mix") == 0) {
            /* The normal batch was already drained. Emit a second, real-time
             * batch only when every emulated frame could be identified. */
            struct MusicMemory mem = music_memory(c);
            int frames = music_render(&c->music, &mem, c->audio);
            if (!frames) return GA_ERR_UNSUPPORTED;
            c->cb.audio(c->cb.user, c->audio, (size_t)frames);
            return GA_OK;
        }
        char *end;
        long n = strtol(value, &end, 10);
        if (*end || n < 1 || n > 16) return GA_ERR_INVALID;
        music_begin(&c->music, (int)n);
        return GA_OK;
    }
    if (strcmp(key, GA_OPT_HOST_MOTION) == 0) { c->host_motion = strcmp(value, "1") == 0; return GA_OK; }
    if (strcmp(key, "gba.hardware") == 0) { /* D-126: "tilt", "gyro", "tilt,gyro" or "none"; set before load_game */
        int hw = 0;
        if (strstr(value, "tilt")) hw |= HW_TILT;
        if (strstr(value, "gyro")) hw |= HW_GYRO;
        if (!hw && strcmp(value, "none") != 0) return GA_ERR_INVALID;
        c->extra_hw = hw;
        return GA_OK;
    }
    if (strcmp(key, "gba.saveType") != 0) return GA_ERR_UNSUPPORTED;
    static const struct { const char* name; int type; } k_types[] = {
        { "auto", SAVEDATA_AUTODETECT }, { "none", SAVEDATA_FORCE_NONE }, { "sram", SAVEDATA_SRAM },
        { "sram512", SAVEDATA_SRAM512 }, { "flash512", SAVEDATA_FLASH512 }, { "flash1m", SAVEDATA_FLASH1M },
        { "eeprom", SAVEDATA_EEPROM }, { "eeprom512", SAVEDATA_EEPROM512 },
    };
    for (size_t i = 0; i < sizeof(k_types) / sizeof(k_types[0]); ++i) {
        if (strcmp(value, k_types[i].name) != 0) continue;
        c->save_type = k_types[i].type;
        if (c->core && c->platform == mPLATFORM_GBA && c->save_type != SAVEDATA_AUTODETECT) {
            GBASavedataForceType(&((struct GBA*) c->core->board)->memory.savedata, (enum SavedataType) c->save_type);
            c->save_crc_clean = save_crc(c);
        }
        return GA_OK;
    }
    return GA_ERR_INVALID;
}

static int load_game(ga_core* c, const uint8_t* data, size_t size) {
    if (!c || !data || size < 0x150 || size > 3 * SIZE_CART0) return GA_ERR_INVALID;
    uint8_t* owned = malloc(rom_capacity(size));
    if (!owned) return GA_ERR_NOMEM;
    memcpy(owned, data, size);
    return install_rom(c, owned, size);
}

static int load_checked_fd(ga_core* c, int fd, uint64_t bytes, ga_check_image_fn check, void* user) {
    if (!c || bytes < 0x150 || bytes > 3 * SIZE_CART0 || ga_check_rom_fd(fd, bytes) != GA_OK) return GA_ERR_INVALID;
    uint8_t* owned = malloc(rom_capacity((size_t)bytes));
    if (!owned) return GA_ERR_NOMEM;
    int result = ga_read_rom_fd(fd, owned, (size_t)bytes);
    if (result == GA_OK && check) result = check(user, owned, (size_t)bytes);
    if (result != GA_OK) { free(owned); return result; }
    return install_rom(c, owned, (size_t)bytes);
}

static int load_game_fd(ga_core* c, int fd, uint64_t bytes) {
    return load_checked_fd(c, fd, bytes, NULL, NULL);
}

GA_EXPORT int ga_core_load_checked_fd(ga_core* c, int fd, uint64_t bytes, ga_check_image_fn check, void* user) {
    return check ? load_checked_fd(c, fd, bytes, check, user) : GA_ERR_INVALID;
}

static const ga_core_api k_api = {
    GA_CORE_ABI_VERSION, info, create, destroy, load_game, unload_game, reset, get_av_info, run_frame,
    state_size, state_save, state_load,
    save_ram_size, save_ram_data, save_ram_dirty, save_ram_mark_clean, save_ram_load, flush_save,
    cheat_set, cheat_clear, memory_read, set_option,
};

GA_EXPORT const ga_core_api* ga_core_get_api(void) { return &k_api; }

GA_EXPORT const ga_core_api_v2* ga_core_query_api(uint32_t version, uint32_t size) {
    static const ga_core_api_v2 extension = { GA_V2_LAYOUT, &k_api, load_game_fd, NULL, ga_mgba_take_rumble };
    return version == GA_CORE_ABI_V2 && size == sizeof(extension) ? &extension : NULL;
}

#ifdef GA_LOCAL_LINK
#include "local_link.inc"
#endif
