// SPDX-License-Identifier: GPL-3.0-only
// D-127 §七: debug-only ABI compatibility probe (built into libga_runtime only for Debug builds; see CMakeLists.txt).
// Talks to a core library through ga_core_api directly, playing an OLD host (pre-D-126 structure sizes, no
// GA_OPT_HOST_MOTION) or a NEW host, and reports what the core wrote and read:
//   out[0] = 1 if nothing was written past the old 32-byte ga_av_info (old host) / past sizeof(ga_av_info) (new host)
//   out[1] = the sensors field as the new host sees it (0 for the old host: it has no such field)
//   out[2], out[3] = 4 bytes of work RAM at [memOffset] after the frames (the test program's sensor readout)
//   out[4] = last run_frame result, out[5] = load_game result
// D-133 round 2 (gap H-5): the library is opened and checked by ga_host::open_core_library, the function the formal
// path uses (table from that library, 22 entries, both ABI versions), and the probe takes the same single-instance
// slot. out[5] = -100 / -101 (ABI mismatch / not loadable) or GA_ERR_STATE (a core is already open): nothing called.
// The input given to run_frame is the old 16-byte part followed by [tail] (the D-126 fields as bytes): an old host's
// memory after its structure is arbitrary, so a core that read it would show the tail's motion in the program.
#include "core_loader.h"
#include "ga_core.h"

#include <dlfcn.h>
#include <jni.h>

#include <cstring>
#include <string>

namespace {
void no_video(void*, const ga_video_frame*) {}
void no_audio(void*, const int16_t*, size_t) {}
}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_AbiProbe_nativeProbe(JNIEnv* env, jclass, jstring libName, jbyteArray rom,
                                                          jboolean newHost, jbyteArray tail, jint frames, jint memOffset,
                                                          jintArray out) {
    jint res[6] = {0, 0, -1, -1, -999, -999};
    if (!ga_host::acquire_instance()) {
        res[5] = GA_ERR_STATE;
        env->SetIntArrayRegion(out, 0, 6, res);
        return;
    }
    const char* name = env->GetStringUTFChars(libName, nullptr);
    ga_host::OpenedCore oc;
    const int opened = ga_host::open_core_library(name, &oc);
    env->ReleaseStringUTFChars(libName, name);
    if (opened != GA_OK) {
        ga_host::release_instance();
        res[5] = opened;
        env->SetIntArrayRegion(out, 0, 6, res);
        return;
    }
    void* lib = oc.lib;
    const ga_core_api* api = oc.api;
    ga_callbacks cb{nullptr, no_video, no_audio};
    ga_core* core = api ? api->create(&cb) : nullptr;
    if (core) {
        if (newHost && api->set_option) api->set_option(core, GA_OPT_HOST_MOTION, "1");
        jsize n = env->GetArrayLength(rom);
        jbyte* data = env->GetByteArrayElements(rom, nullptr);
        res[5] = api->load_game(core, reinterpret_cast<const uint8_t*>(data), static_cast<size_t>(n));
        env->ReleaseByteArrayElements(rom, data, JNI_ABORT);

        unsigned char av[64];
        // the host's structure is zero-initialised as jni_bridge does (`ga_av_info av{}`), the bytes after it are a
        // canary (run rd-engine-d127-12111247 a03: without zeroing, a core that does not write `sensors` left 0xCC there)
        const size_t limit = newHost ? sizeof(ga_av_info) : offsetof(ga_av_info, sensors);
        std::memset(av, 0xCC, sizeof av);
        std::memset(av, 0, limit);
        api->get_av_info(core, reinterpret_cast<ga_av_info*>(av));
        bool intact = true;
        for (size_t i = limit; i < sizeof av; ++i) intact = intact && av[i] == 0xCC;
        // the new layout pads `sensors` to 40 bytes; bytes 36..39 are padding the core need not touch
        res[0] = intact ? 1 : 0;
        if (newHost) { uint32_t sensors; std::memcpy(&sensors, av + offsetof(ga_av_info, sensors), 4); res[1] = static_cast<jint>(sensors); }

        unsigned char in[sizeof(ga_input_state)];
        std::memset(in, 0, sizeof in);
        jsize tn = env->GetArrayLength(tail);
        const size_t room = sizeof in - offsetof(ga_input_state, accel_x);
        env->GetByteArrayRegion(tail, 0, static_cast<jsize>(static_cast<size_t>(tn) < room ? tn : room),
                                reinterpret_cast<jbyte*>(in + offsetof(ga_input_state, accel_x)));
        for (jint f = 0; f < frames; ++f) res[4] = api->run_frame(core, reinterpret_cast<const ga_input_state*>(in));
        uint8_t mem[4] = {0, 0, 0, 0};
        if (api->memory_read && api->memory_read(core, GA_MEM_WORK_RAM, static_cast<uint32_t>(memOffset), mem, 4) == GA_OK) {
            res[2] = mem[0] | (mem[1] << 8);
            res[3] = mem[2] | (mem[3] << 8);
        }
        api->destroy(core);
    }
    if (lib) dlclose(lib);
    ga_host::release_instance();
    env->SetIntArrayRegion(out, 0, 6, res);
}
