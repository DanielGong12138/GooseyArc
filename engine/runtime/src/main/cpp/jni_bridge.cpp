// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Little Goosey contributors
//
// JNI bridge between Kotlin (NativeBridge.kt) and any core implementing ga_core.h.
// Cores are separate shared libraries loaded with dlopen; this file knows nothing about any core.

#include "core_loader.h"
#include "ga_core.h"
#include "ga_rom_fd.h"
#include <memory>

#include <android/log.h>
#include <dlfcn.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <new>
#include <string>
#include <vector>

#define LOG_TAG "GaRuntime"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

using ga_host::kErrAbiMismatch;
using ga_host::kErrLoadFailed;

struct Session {
    void* lib = nullptr;
    const ga_core_api* api = nullptr;
    const ga_core_api_v2* v2 = nullptr;
    ga_load_checked_fd_fn load_checked = nullptr;
    ga_core* core = nullptr;
    std::mutex frame_mutex;
    std::vector<uint32_t> frame_argb;
    uint32_t frame_w = 0;
    uint32_t frame_h = 0;
    // D-133 (gap H-1): screens the loaded game reports (ga_av_info.screens). Each video callback is placed by its
    // ga_video_frame.screen: screen s at rows s * height, so a two-screen core that calls back once per screen (melonDS:
    // 0 = top, 1 = bottom) and one that hands over the stacked picture as screen 0 (MockCore) both give the composite
    // the host draws (top over bottom, DualScreenView).
    uint32_t screens = 1;
    std::atomic<int64_t> audio_frames{0};
    // E5-C (X-AUDIO-01): samples handed over by the core, taken by the core thread after each run (both on the core
    // thread, so no lock). Bounded: when full, new samples are dropped and counted; nothing is kept unless capture is on.
    bool audio_capture = false;
    size_t audio_cap = 0;                 // interleaved int16 samples
    std::vector<int16_t> audio_pcm;
    int64_t audio_dropped = 0;            // stereo frames dropped because the buffer was full
};

// Only one core instance may exist at a time (FUNCTIONAL_SPEC §22.3): ga_host::acquire_instance (core_loader.cpp),
// shared with the debug ABI probe since D-133 round 2 (H-5).

void on_video(void* user, const ga_video_frame* f) {
    auto* s = static_cast<Session*>(user);
    if (!s || !f || !f->pixels) return;
    if (f->format != GA_PIXEL_RGBA8888 && f->format != GA_PIXEL_BGRX8888) return;
    if (f->screen >= 2 || f->width == 0 || f->height == 0 || f->width > 4096 || f->height > 4096 || f->pitch_bytes < f->width * 4) return;
    std::lock_guard<std::mutex> lock(s->frame_mutex);
    const uint32_t row0 = f->screen * f->height;
    const uint32_t need = row0 + f->height;
    if (f->width != s->frame_w || (f->screen == 0 && s->screens <= 1)) {
        s->frame_w = f->width;
        s->frame_h = need;
    } else if (need > s->frame_h) {
        s->frame_h = need;
    }
    s->frame_argb.resize(static_cast<size_t>(s->frame_w) * s->frame_h);
    const auto* src = static_cast<const uint8_t*>(f->pixels);
    for (uint32_t y = 0; y < f->height; ++y) {
        const auto* row = reinterpret_cast<const uint32_t*>(src + static_cast<size_t>(y) * f->pitch_bytes);
        uint32_t* dst = s->frame_argb.data() + static_cast<size_t>(row0 + y) * f->width;
        if (f->format == GA_PIXEL_BGRX8888) {
            for (uint32_t x = 0; x < f->width; ++x) dst[x] = row[x] | 0xFF000000u;
            continue;
        }
        for (uint32_t x = 0; x < f->width; ++x) {
            const uint32_t p = row[x];  // memory order R,G,B,A (little endian 0xAABBGGRR)
            const uint32_t r = p & 0xFFu, g = (p >> 8) & 0xFFu, b = (p >> 16) & 0xFFu, a = (p >> 24) & 0xFFu;
            dst[x] = (a << 24) | (r << 16) | (g << 8) | b;  // Android ARGB_8888 int
        }
    }
}

void on_audio(void* user, const int16_t* pcm, size_t frames) {
    auto* s = static_cast<Session*>(user);
    if (!s) return;
    s->audio_frames += static_cast<int64_t>(frames);
    if (!s->audio_capture || !pcm || frames == 0) return;
    const size_t room = s->audio_cap > s->audio_pcm.size() ? (s->audio_cap - s->audio_pcm.size()) / 2 : 0;
    const size_t take = frames < room ? frames : room;
    s->audio_pcm.insert(s->audio_pcm.end(), pcm, pcm + take * 2);
    s->audio_dropped += static_cast<int64_t>(frames - take);
}

Session* from(jlong handle) { return reinterpret_cast<Session*>(handle); }

struct ImageCheck {
    JNIEnv* env;
    jobject predicate;
    jmethodID test;
};

// The Java predicate computes a digest synchronously and exposes only that digest
// to its caller. No view of the borrowed native storage survives this callback.
int check_image(void* context, const uint8_t* data, size_t bytes) {
    auto* check = static_cast<ImageCheck*>(context);
    auto* env = check->env;
    jobject buffer = env->NewDirectByteBuffer(const_cast<uint8_t*>(data), static_cast<jlong>(bytes));
    if (!buffer) return GA_ERR_NOMEM;
    const jboolean match = env->CallBooleanMethod(check->predicate, check->test, buffer);
    env->DeleteLocalRef(buffer);
    if (env->ExceptionCheck()) return GA_ERR_IO;
    return match ? GA_OK : GA_ERR_INVALID;
}

int finish_load(Session* s, int r) {
    // A rejected DS replacement leaves the previous cart running, including both screens.
    if (r != GA_OK && s->api->info()->platforms == GA_PLATFORM_NDS) return r;
    ga_av_info av{};
    if (r == GA_OK) s->api->get_av_info(s->core, &av);
    {
        std::lock_guard<std::mutex> lock(s->frame_mutex);
        s->screens = (r == GA_OK && av.screens >= 2) ? 2 : 1;
        s->frame_w = s->frame_h = 0;
        s->frame_argb.clear();
    }
    return r;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeOpen(JNIEnv* env, jobject, jstring libName, jintArray outError) {
    auto set_err = [&](jint code) {
        if (outError && env->GetArrayLength(outError) > 0) env->SetIntArrayRegion(outError, 0, 1, &code);
    };
    if (!ga_host::acquire_instance()) {
        set_err(GA_ERR_STATE);
        return 0;
    }
    const char* name = env->GetStringUTFChars(libName, nullptr);
    ga_host::OpenedCore oc;
    const int opened = ga_host::open_core_library(name, &oc);
    env->ReleaseStringUTFChars(libName, name);
    if (opened != GA_OK) {
        ga_host::release_instance();
        set_err(opened);
        return 0;
    }
    void* lib = oc.lib;
    const ga_core_api* api = oc.api;
    auto* s = new (std::nothrow) Session();
    if (!s) {
        dlclose(lib);
        ga_host::release_instance();
        set_err(GA_ERR_NOMEM);
        return 0;
    }
    s->lib = lib;
    s->api = api;
    s->v2 = oc.v2;
    s->load_checked = oc.load_checked;
    ga_callbacks cb{s, on_video, on_audio};
    s->core = api->create(&cb);
    // D-126: this host passes the appended motion fields of ga_input_state (a core that does not know the option ignores it)
    if (s->core && api->set_option) {
        api->set_option(s->core, GA_OPT_HOST_MOTION, "1");
        api->set_option(s->core, GA_OPT_HOST_BGRX, "1");
    }
    if (!s->core) {
        dlclose(lib);
        delete s;
        ga_host::release_instance();
        set_err(GA_ERR_NOMEM);
        return 0;
    }
    set_err(GA_OK);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeClose(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    if (!s) return;
    if (s->core) {
        s->api->unload_game(s->core);
        s->api->destroy(s->core);
    }
    if (s->lib) dlclose(s->lib);
    delete s;
    ga_host::release_instance();
}

// Returns {id, name, version, license} and writes {capabilities, isTestCore} into outNums.
JNIEXPORT jobjectArray JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeInfo(JNIEnv* env, jobject, jlong h, jlongArray outNums) {
    Session* s = from(h);
    const ga_core_info* i = s->api->info();
    jclass str = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(4, str, nullptr);
    const char* fields[4] = {i->id, i->name, i->version, i->license_spdx};
    for (int k = 0; k < 4; ++k) env->SetObjectArrayElement(arr, k, env->NewStringUTF(fields[k] ? fields[k] : ""));
    jlong nums[2] = {static_cast<jlong>(i->capabilities), static_cast<jlong>(i->is_test_core)};
    env->SetLongArrayRegion(outNums, 0, 2, nums);
    return arr;
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLoadGame(JNIEnv* env, jobject, jlong h, jbyteArray rom) {
    Session* s = from(h);
    jsize n = env->GetArrayLength(rom);
    // D-133 round 2 (gap H-2): the core reads the Java array in place (GetByteArrayElements may hand over a third copy of
    // the entire file). Inside the critical region only the core's load_game runs: it copies the data into its
    // own memory and parses the header (no JNI call, no lock shared with another Java thread, no wait).
    void* data = env->GetPrimitiveArrayCritical(rom, nullptr);
    if (!data) { env->ExceptionClear(); return GA_ERR_NOMEM; }
    int r = s->api->load_game(s->core, static_cast<const uint8_t*>(data), static_cast<size_t>(n));
    env->ReleasePrimitiveArrayCritical(rom, data, JNI_ABORT);
    return finish_load(s, r);
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeAbi(JNIEnv*, jobject, jlong h) {
    return from(h)->v2 ? GA_CORE_ABI_V2 : GA_CORE_ABI_VERSION;
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLoadGameFd(JNIEnv*, jobject, jlong h, jint fd, jlong bytes) {
    Session* s = from(h);
    if (bytes <= 0 || ga_check_rom_fd(fd, static_cast<uint64_t>(bytes)) != GA_OK) return GA_ERR_INVALID;
    if (s->v2) {
        int result = s->v2->load_game_fd(s->core, fd, static_cast<uint64_t>(bytes));
        // A DS-only adapter rejects DSi-only carts at the header. Do not reread up to 1 GiB.
        if (result != GA_ERR_UNSUPPORTED || s->api->info()->platforms == GA_PLATFORM_NDS)
            return finish_load(s, result);
    }
    // A legacy core copies input before returning. Never hold a Java array across this fallback.
    const size_t size = static_cast<size_t>(bytes);
    std::unique_ptr<uint8_t[]> owned(new (std::nothrow) uint8_t[size]);
    if (!owned) return GA_ERR_NOMEM;
    int result = ga_read_rom_fd(fd, owned.get(), size);
    if (result != GA_OK) return result;
    return finish_load(s, s->api->load_game(s->core, owned.get(), size));
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLoadCheckedGameFd(
        JNIEnv* env, jobject, jlong h, jint fd, jlong bytes, jobject predicate) {
    Session* s = from(h);
    if (!predicate || bytes <= 0 || ga_check_rom_fd(fd, static_cast<uint64_t>(bytes)) != GA_OK) return GA_ERR_INVALID;
    // Do not retry an identity rejection as an ordinary unchecked load.
    if (!s->load_checked) return GA_ERR_UNSUPPORTED;
    jclass type = env->GetObjectClass(predicate);
    if (!type) return GA_ERR_NOMEM;
    jmethodID test = env->GetMethodID(type, "test", "(Ljava/lang/Object;)Z");
    env->DeleteLocalRef(type);
    if (!test) return GA_ERR_STATE;
    ImageCheck check{env, predicate, test};
    int r = s->load_checked(s->core, fd, static_cast<uint64_t>(bytes), check_image, &check);
    return r == GA_OK ? finish_load(s, r) : r;
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeMicInput(
        JNIEnv* env, jobject, jlong h, jshortArray pcm, jint count) {
    Session* s = from(h);
    if (!s->v2 || !s->v2->mic_input) return GA_ERR_UNSUPPORTED;
    if (!pcm || count < 0 || count > env->GetArrayLength(pcm)) return GA_ERR_INVALID;
    if (!count) return s->v2->mic_input(s->core, nullptr, 0);
    auto* samples = env->GetShortArrayElements(pcm, nullptr);
    if (!samples) { env->ExceptionClear(); return GA_ERR_NOMEM; }
    int result = s->v2->mic_input(s->core, samples, static_cast<size_t>(count));
    env->ReleaseShortArrayElements(pcm, samples, JNI_ABORT);
    return result;
}

JNIEXPORT jboolean JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeTakeRumble(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    return s->v2 && s->v2->take_rumble && s->v2->take_rumble(s->core) > 0;
}

// out = {width, height, screens, fps*1000000 (rounded), sampleRate, sensors}. D-133: height is the height of the composite
// frame the bridge delivers (ga_av_info.height of one screen x screens, all screens stacked), which is what the host
// allocates and draws; width is one screen's width.
// D-125 (REVIEW-P6-12): fps*1000 truncated the GBA rate 59.7275006 to 59.727, so the host paced the core 8.4 ppm slow
// (~0.4 sound frames per second short of 48 kHz). Micro-frames per second keep it to 0.01 ppm and still fit a jint.
JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeAvInfo(JNIEnv* env, jobject, jlong h, jintArray out) {
    Session* s = from(h);
    ga_av_info av{};
    s->api->get_av_info(s->core, &av);
    const uint32_t screens = av.screens >= 2 ? 2 : 1;
    jint v[6] = {static_cast<jint>(av.width), static_cast<jint>(av.height * screens), static_cast<jint>(av.screens),
                 static_cast<jint>(std::llround(av.fps * 1000000.0)), static_cast<jint>(av.sample_rate),
                 static_cast<jint>(av.sensors)};
    env->SetIntArrayRegion(out, 0, std::min<jint>(6, env->GetArrayLength(out)), v);
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeRunFrame(JNIEnv*, jobject, jlong h, jint buttons, jint turbo,
                                                                  jint tx, jint ty, jboolean tdown, jboolean mic, jboolean lid,
                                                                  jint ax, jint ay, jint az, jboolean mvalid, jint gx, jint gy, jint gz) {
    Session* s = from(h);
    ga_input_state in{};
    in.buttons = static_cast<uint32_t>(buttons);
    in.turbo = static_cast<uint32_t>(turbo);
    in.touch_x = static_cast<int16_t>(tx);
    in.touch_y = static_cast<int16_t>(ty);
    in.touch_down = tdown ? 1 : 0;
    in.mic_blow = mic ? 1 : 0;
    in.lid_closed = lid ? 1 : 0;
    // D-126: cartridge motion sensors (milli-g, milli-degrees per second; clamped to the field range)
    auto g16 = [](jint v) { return static_cast<int16_t>(std::clamp<jint>(v, -32767, 32767)); };
    in.accel_x = g16(ax); in.accel_y = g16(ay); in.accel_z = g16(az);
    in.motion_valid = mvalid ? 1 : 0;
    in.gyro_x = gx; in.gyro_y = gy; in.gyro_z = gz;
    return s->api->run_frame(s->core, &in);
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeReadFrame(JNIEnv* env, jobject, jlong h, jintArray out, jintArray outSize) {
    Session* s = from(h);
    std::lock_guard<std::mutex> lock(s->frame_mutex);
    jint size[2] = {static_cast<jint>(s->frame_w), static_cast<jint>(s->frame_h)};
    env->SetIntArrayRegion(outSize, 0, 2, size);
    const jsize n = static_cast<jsize>(s->frame_argb.size());
    if (n == 0 || env->GetArrayLength(out) < n) return 0;
    env->SetIntArrayRegion(out, 0, n, reinterpret_cast<const jint*>(s->frame_argb.data()));
    return n;
}

JNIEXPORT jbyteArray JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeSaveState(JNIEnv* env, jobject, jlong h) {
    Session* s = from(h);
    size_t n = s->api->state_size(s->core);
    if (n == 0) return nullptr;
    // D-125 RD-FIND-01: the core writes straight into the Java array (no temporary std::vector: value-initialising
    // ~400 kB element by element plus a second copy cost ~37 ms per rewind snapshot in the unoptimised debug build).
    // D-127 audit: the array is exactly state_size bytes and state_save refuses a smaller buffer; the core thread is the
    // only caller (GameRuntime.onCore / the rewind tick), so state_size and state_save see the same core. Inside the
    // critical region only the core's serializer runs (memcpy of RAM/VRAM/registers, no JNI call, no lock, no wait on
    // another Java thread; its logger only writes to logcat) - well under the "short and non-blocking" JNI rule. On any
    // failure no array is returned (the caller keeps no snapshot), and an OutOfMemoryError from the allocation is
    // cleared so a skipped snapshot never kills the core thread; a quick save then reports failure as before.
    if (n > static_cast<size_t>(INT32_MAX)) return nullptr;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(n));
    if (!arr || env->ExceptionCheck()) { env->ExceptionClear(); return nullptr; }
    void* dst = env->GetPrimitiveArrayCritical(arr, nullptr);
    if (!dst) { env->ExceptionClear(); env->DeleteLocalRef(arr); return nullptr; }
    int r = s->api->state_save(s->core, dst, n);
    env->ReleasePrimitiveArrayCritical(arr, dst, r == GA_OK ? 0 : JNI_ABORT);
    if (r != GA_OK) { env->DeleteLocalRef(arr); return nullptr; }
    return arr;
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLoadState(JNIEnv* env, jobject, jlong h, jbyteArray state) {
    Session* s = from(h);
    if (!state) return GA_ERR_INVALID;
    jsize n = env->GetArrayLength(state);
    jbyte* data = env->GetByteArrayElements(state, nullptr);
    // Large DS states can fail to acquire a JNI copy. Never decode or release a null buffer.
    if (!data) { env->ExceptionClear(); return GA_ERR_NOMEM; }
    int r = s->api->state_load(s->core, data, static_cast<size_t>(n));
    env->ReleaseByteArrayElements(state, data, JNI_ABORT);
    return r;
}

JNIEXPORT jbyteArray JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeSaveRam(JNIEnv* env, jobject, jlong h) {
    Session* s = from(h);
    size_t n = s->api->save_ram_size(s->core);
    if (n == 0 || n > static_cast<size_t>(INT32_MAX)) return nullptr;
    const uint8_t* data = s->api->save_ram_data(s->core);
    if (!data) return nullptr;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(n));
    if (!arr) { env->ExceptionClear(); return nullptr; }
    env->SetByteArrayRegion(arr, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte*>(data));
    if (env->ExceptionCheck()) { env->ExceptionClear(); env->DeleteLocalRef(arr); return nullptr; }
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeSaveRamDirty(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    return s->api->save_ram_dirty(s->core) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeAudioFrames(JNIEnv*, jobject, jlong h) {
    return from(h)->audio_frames.load();
}

// E5-C: audio hand-over (core thread only, like every call into a session). Not part of the core ABI.
JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeAudioCapture(JNIEnv*, jobject, jlong h, jboolean on, jint capFrames) {
    Session* s = from(h);
    s->audio_capture = on;
    s->audio_cap = on && capFrames > 0 ? static_cast<size_t>(capFrames) * 2 : 0;
    s->audio_pcm.clear();
    if (on) s->audio_pcm.reserve(s->audio_cap);
    else s->audio_pcm.shrink_to_fit();
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeAudioRead(JNIEnv* env, jobject, jlong h, jshortArray out) {
    Session* s = from(h);
    const size_t n = std::min(s->audio_pcm.size(), static_cast<size_t>(env->GetArrayLength(out)) & ~static_cast<size_t>(1));
    if (n == 0) return 0;
    env->SetShortArrayRegion(out, 0, static_cast<jsize>(n), reinterpret_cast<const jshort*>(s->audio_pcm.data()));
    s->audio_pcm.erase(s->audio_pcm.begin(), s->audio_pcm.begin() + static_cast<std::ptrdiff_t>(n));
    return static_cast<jint>(n);
}

JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeAudioClear(JNIEnv*, jobject, jlong h) {
    from(h)->audio_pcm.clear();
}

JNIEXPORT jlong JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeAudioDropped(JNIEnv*, jobject, jlong h) {
    return from(h)->audio_dropped;
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLoadSaveRam(JNIEnv* env, jobject, jlong h, jbyteArray data) {
    Session* s = from(h);
    if (!s->api->save_ram_load) return GA_ERR_UNSUPPORTED;
    if (!data) return GA_ERR_INVALID;
    jsize n = env->GetArrayLength(data);
    jbyte* d = env->GetByteArrayElements(data, nullptr);
    if (!d) { env->ExceptionClear(); return GA_ERR_NOMEM; }
    int r = s->api->save_ram_load(s->core, reinterpret_cast<const uint8_t*>(d), static_cast<size_t>(n));
    env->ReleaseByteArrayElements(data, d, JNI_ABORT);
    return r;
}

JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeMarkSaveRamClean(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    if (s->api->save_ram_mark_clean) s->api->save_ram_mark_clean(s->core);
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeFlushSave(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    return s->api->flush_save ? s->api->flush_save(s->core) : GA_ERR_UNSUPPORTED;
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeSetOption(JNIEnv* env, jobject, jlong h, jstring key, jstring value) {
    Session* s = from(h);
    if (!s->api->set_option) return GA_ERR_UNSUPPORTED;
    const char* k = env->GetStringUTFChars(key, nullptr);
    const char* v = env->GetStringUTFChars(value, nullptr);
    const int r = s->api->set_option(s->core, k, v);
    env->ReleaseStringUTFChars(key, k);
    env->ReleaseStringUTFChars(value, v);
    return r;
}

// Reset Game: the core's own reset (ga_core_api.reset, ABI v1 unchanged). The last picture stays until the core draws
// the first frame after the reset; the caller runs that frame before showing anything.
JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeReset(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    if (!s || !s->core || !s->api->reset) return GA_ERR_UNSUPPORTED;
    s->api->reset(s->core);
    return GA_OK;
}

// D-124 M-5: cheats through the existing ga_core_api.cheat_set / cheat_clear (ABI unchanged). code null = remove.
JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeCheatSet(JNIEnv* env, jobject, jlong h, jint index, jboolean enabled, jstring code, jint format) {
    Session* s = from(h);
    if (!s || !s->core || !s->api->cheat_set) return GA_ERR_UNSUPPORTED;
    if (!code) return s->api->cheat_set(s->core, (uint32_t) index, enabled ? 1 : 0, nullptr, (uint32_t) format);
    const char* c = env->GetStringUTFChars(code, nullptr);
    if (!c) return GA_ERR_NOMEM;
    const int r = s->api->cheat_set(s->core, (uint32_t) index, enabled ? 1 : 0, c, (uint32_t) format);
    env->ReleaseStringUTFChars(code, c);
    return r;
}

JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeCheatClear(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    if (s && s->core && s->api->cheat_clear) s->api->cheat_clear(s->core);
}

// Asked before any irreversible step of Reset Game: does the core have a reset at all? Calls nothing in the core.
JNIEXPORT jboolean JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeCanReset(JNIEnv*, jobject, jlong h) {
    Session* s = from(h);
    return (s && s->core && s->api->reset) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeMemoryRead(JNIEnv* env, jobject, jlong h, jint region, jint offset, jint length) {
    Session* s = from(h);
    if (!s->api->memory_read || offset < 0 || length <= 0 || length > (64 << 20)) return nullptr;
    std::vector<uint8_t> buf(static_cast<size_t>(length));
    if (s->api->memory_read(s->core, static_cast<uint32_t>(region), static_cast<uint32_t>(offset), buf.data(), buf.size()) != GA_OK) return nullptr;
    jbyteArray arr = env->NewByteArray(length);
    env->SetByteArrayRegion(arr, 0, length, reinterpret_cast<const jbyte*>(buf.data()));
    return arr;
}

}  // extern "C"

#include "local_link.inc"
