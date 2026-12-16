/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 *
 * GooseyArc unified emulator core ABI, v1 base and optional v2 extension.
 *
 * Every core still exports ga_core_get_api() for legacy hosts. The optional
 * ga_core_query_api() negotiates a checked extension over that exact table.
 * The host (engine/runtime) loads the library, checks abi_version and talks to the core only
 * through this table. Cores must not depend on Android UI or JNI.
 *
 * Designed for GooseyArc from FUNCTIONAL_SPEC §22.3. Concepts (single-frame run, serialize,
 * memory regions, callbacks) are common to emulator frontends and to the public libretro API;
 * no code from any other project is used here.
 */
#ifndef GA_CORE_H
#define GA_CORE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define GA_CORE_ABI_VERSION 1u

#if defined(__GNUC__)
#define GA_EXPORT __attribute__((visibility("default")))
#else
#define GA_EXPORT
#endif

/* ---- result codes ---- */
enum {
    GA_OK = 0,
    GA_ERR_UNSUPPORTED = -1,
    GA_ERR_INVALID = -2,
    GA_ERR_STATE = -3,
    GA_ERR_IO = -4,
    GA_ERR_NOMEM = -5
};

/* ---- platforms (bit mask) ---- */
enum {
    GA_PLATFORM_GB = 1u << 0,
    GA_PLATFORM_GBC = 1u << 1,
    GA_PLATFORM_GBA = 1u << 2,
    GA_PLATFORM_GBA_EXT = 1u << 3,
    GA_PLATFORM_NDS = 1u << 4,
    GA_PLATFORM_FC = 1u << 5,
    GA_PLATFORM_TEST = 1u << 31
};

/* ---- capabilities (bit mask, mirrors CoreCapability.kt) ---- */
enum {
    GA_CAP_SAVESTATE = 1u << 0,
    GA_CAP_SAVE_RAM = 1u << 1,
    GA_CAP_FORCE_FLUSH = 1u << 2,
    GA_CAP_CHEATS = 1u << 3,
    GA_CAP_MEMORY_READ = 1u << 4,
    GA_CAP_MULTI_SCREEN = 1u << 5,
    GA_CAP_TOUCH = 1u << 6,
    GA_CAP_MICROPHONE = 1u << 7,
    GA_CAP_LID = 1u << 8,
    GA_CAP_MOTION = 1u << 9    /* D-126: reads ga_input_state accel_* / gyro_z for cartridge motion sensors */
};

/* ---- buttons (bit positions, mirrors Buttons.kt) ---- */
enum {
    GA_BTN_A = 1u << 0, GA_BTN_B = 1u << 1, GA_BTN_SELECT = 1u << 2, GA_BTN_START = 1u << 3,
    GA_BTN_RIGHT = 1u << 4, GA_BTN_LEFT = 1u << 5, GA_BTN_UP = 1u << 6, GA_BTN_DOWN = 1u << 7,
    GA_BTN_R = 1u << 8, GA_BTN_L = 1u << 9, GA_BTN_X = 1u << 10, GA_BTN_Y = 1u << 11
};

/* GA_PIXEL_BGRX8888 requires explicit host opt-in. The unused byte is ignored, output is opaque. */
enum { GA_PIXEL_RGBA8888 = 1, GA_PIXEL_BGRX8888 = 2 };
#define GA_OPT_HOST_BGRX "ga.host.bgrx"

/* memory regions for memory_read (F-CHT-03) */
enum { GA_MEM_WORK_RAM = 1, GA_MEM_WORK_RAM_2 = 2, GA_MEM_SAVE_RAM = 3 };

typedef struct ga_core_info {
    uint32_t abi_version;
    const char* id;            /* stable id, e.g. "mock" */
    const char* name;          /* display name */
    const char* version;       /* core version string */
    const char* license_spdx;  /* SPDX identifier of the core's license */
    uint32_t platforms;        /* GA_PLATFORM_* mask */
    uint64_t capabilities;     /* GA_CAP_* mask */
    uint32_t is_test_core;     /* 1 = development test core; must never run library games */
} ga_core_info;

typedef struct ga_av_info {
    uint32_t width, height;    /* nominal frame size of one screen */
    uint32_t screens;          /* 1, or 2 for NDS */
    double fps;
    double sample_rate;
    uint32_t sensors;          /* D-126 (appended): GA_SENSOR_* the loaded game's cartridge has; 0 = none */
} ga_av_info;

/* D-126: cartridge motion sensors (ga_av_info.sensors) */
enum { GA_SENSOR_ACCEL = 1u << 0, GA_SENSOR_GYRO = 1u << 1 };

typedef struct ga_input_state {
    uint32_t buttons;          /* GA_BTN_* currently held */
    uint32_t turbo;            /* GA_BTN_* in turbo mode (host alternates per frame, F-INP-05) */
    int16_t touch_x, touch_y;  /* NDS lower screen, 0..255 x 0..191 */
    uint8_t touch_down;
    uint8_t mic_blow;
    uint8_t lid_closed;
    uint8_t reserved;
    /* D-126 (appended; offsets above unchanged): the phone's motion, for cartridges with a motion sensor (GBA tilt /
     * gyro cartridges, GB MBC7). Screen frame of the game picture: x right, y up, z out of the screen. Zero when the
     * host has no sensor or the game has none (ga_av_info.sensors). Read only by cores with GA_CAP_MOTION. */
    int16_t accel_x, accel_y, accel_z; /* acceleration as an accelerometer reads it, milli-g (lying face up: z = +1000) */
    int16_t motion_valid;              /* 1 = the fields hold a fresh reading; 0 = none (core uses a resting value) */
    int32_t gyro_x, gyro_y, gyro_z;    /* angular rate, milli-degrees per second, right-handed (z > 0 = counter-clockwise as seen) */
} ga_input_state;

typedef struct ga_video_frame {
    const void* pixels;
    uint32_t width, height, pitch_bytes;
    uint32_t format;           /* GA_PIXEL_* */
    uint32_t screen;           /* 0 = top/only, 1 = bottom */
} ga_video_frame;

typedef void (*ga_video_cb)(void* user, const ga_video_frame* frame);
typedef void (*ga_audio_cb)(void* user, const int16_t* interleaved_stereo, size_t frames);

typedef struct ga_callbacks {
    void* user;
    ga_video_cb video;
    ga_audio_cb audio;
} ga_callbacks;

typedef struct ga_core ga_core; /* opaque */

typedef struct ga_core_api {
    uint32_t abi_version;
    const ga_core_info* (*info)(void);

    ga_core* (*create)(const ga_callbacks* callbacks);
    void (*destroy)(ga_core* core);

    int (*load_game)(ga_core* core, const uint8_t* data, size_t size);
    void (*unload_game)(ga_core* core);
    void (*reset)(ga_core* core);
    void (*get_av_info)(ga_core* core, ga_av_info* out);
    int (*run_frame)(ga_core* core, const ga_input_state* input);

    size_t (*state_size)(ga_core* core);
    int (*state_save)(ga_core* core, void* buffer, size_t size);
    int (*state_load)(ga_core* core, const void* buffer, size_t size);

    size_t (*save_ram_size)(ga_core* core);       /* actual reported save size (SAVE_SPEC §2.2) */
    const uint8_t* (*save_ram_data)(ga_core* core);
    int (*save_ram_dirty)(ga_core* core);
    void (*save_ram_mark_clean)(ga_core* core);
    int (*save_ram_load)(ga_core* core, const uint8_t* data, size_t size);
    int (*flush_save)(ga_core* core);             /* force pending writes (F-NDS-08); GA_ERR_UNSUPPORTED if none */

    int (*cheat_set)(ga_core* core, uint32_t index, int enabled, const char* code, uint32_t format);
    void (*cheat_clear)(ga_core* core);

    int (*memory_read)(ga_core* core, uint32_t region, uint32_t offset, void* out, size_t length);
    int (*set_option)(ga_core* core, const char* key, const char* value);
} ga_core_api;

/* D-126 layout check (append-only growth; offsets of the original fields unchanged). A core may read the motion
 * fields of ga_input_state only after the host called set_option(GA_OPT_HOST_MOTION, "1"): an older host passes the
 * shorter structure and never sends that option. Likewise a core may WRITE ga_av_info.sensors (and may clear the
 * structure beyond offsetof(ga_av_info, sensors) == 32, the pre-D-126 size) only after that option. A host reads
 * ga_av_info.sensors from a zero-initialised structure, so an older core that does not write it reports 0.
 * Hence: new host + new core = sensors; old host + new core = no access past the old sizes (D-127 audit: mGBA
 * get_av_info cleared sizeof(ga_av_info) before - fixed); new host + old core = sensors 0, no motion fed;
 * core without sensors (mock) = sensors 0. */
#define GA_OPT_HOST_MOTION "ga.host.motion"
#if defined(__cplusplus)
static_assert(offsetof(ga_input_state, reserved) == 15 && offsetof(ga_input_state, accel_x) == 16 && sizeof(ga_input_state) == 36, "ga_input_state layout");
static_assert(offsetof(ga_av_info, sample_rate) == 24 && offsetof(ga_av_info, sensors) == 32 && sizeof(ga_av_info) == 40, "ga_av_info layout");
#elif defined(__STDC_VERSION__) && __STDC_VERSION__ >= 201112L
_Static_assert(offsetof(ga_input_state, reserved) == 15 && offsetof(ga_input_state, accel_x) == 16 && sizeof(ga_input_state) == 36, "ga_input_state layout");
_Static_assert(offsetof(ga_av_info, sample_rate) == 24 && offsetof(ga_av_info, sensors) == 32 && sizeof(ga_av_info) == 40, "ga_av_info layout");
#endif

typedef const ga_core_api* (*ga_core_get_api_fn)(void);

GA_EXPORT const ga_core_api* ga_core_get_api(void);

/* D-135. The v1 table, info and version remain binary-compatible. A new
 * host checks v1 first, then requests this extension only if exported.
 * load_game_fd borrows a readable, whole regular file for this call only.
 * The caller owns the descriptor. Neither its position nor lifetime changes.
 * Success transfers no FD or mapping. Each core owns its own ROM storage.
 * Optional PCM and cartridge feedback callbacks run on the core thread. */
#define GA_CORE_ABI_V2 2u
typedef struct ga_core_api_v2 {
    uint32_t abi_version, struct_size;
    uint32_t base_size, input_size, av_size, callbacks_size;
    const ga_core_api* base;
    int (*load_game_fd)(ga_core*, int fd, uint64_t bytes);
    int (*mic_input)(ga_core*, const int16_t* samples, size_t count);
    int (*take_rumble)(ga_core*);
} ga_core_api_v2;

#define GA_V2_LAYOUT GA_CORE_ABI_V2, sizeof(ga_core_api_v2), sizeof(ga_core_api), \
    sizeof(ga_input_state), sizeof(ga_av_info), sizeof(ga_callbacks)
typedef const ga_core_api_v2* (*ga_core_query_api_fn)(uint32_t version, uint32_t size);
GA_EXPORT const ga_core_api_v2* ga_core_query_api(uint32_t version, uint32_t size);

#ifdef __cplusplus
}
#endif

#endif /* GA_CORE_H */
