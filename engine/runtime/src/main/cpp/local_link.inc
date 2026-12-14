// SPDX-License-Identifier: GPL-3.0-only
// A pair occupies exactly one process slot. Never expose a closeable single
// session to the UI while its serial/wireless driver references both peers.
#include "ga_local_link.h"
namespace {
struct LinkOwner {
    ga_host::OpenedCore library{};
    Session peers[2];
    const ga_local_link* driver = nullptr;
    void* cable = nullptr;

    ~LinkOwner() {
        if (cable) driver->disconnect(cable);
        for (auto& s : peers) if (s.core) s.api->destroy(s.core);
        if (library.lib) dlclose(library.lib);
        ga_host::release_instance();
    }
};
}

extern "C" {
JNIEXPORT jlong JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLinkOpen(JNIEnv*, jobject, jboolean nds) {
    if (!ga_host::acquire_instance()) return 0;
    std::unique_ptr<LinkOwner> room(new (std::nothrow) LinkOwner());
    if (!room) { ga_host::release_instance(); return 0; }
    auto& lib = room->library;
    if (ga_host::open_core_library(nds ? "ga_melonds" : "ga_mgba", &lib) != GA_OK) return 0;
    auto query = reinterpret_cast<ga_link_query_fn>(dlsym(lib.lib, "ga_query_local_link"));
    auto owned = [&](const void* address) {
        Dl_info api{}, symbol{};
        return address && dladdr(lib.api, &api) && dladdr(address, &symbol) &&
            api.dli_fbase == symbol.dli_fbase;
    };
    if (!owned(reinterpret_cast<const void*>(query))) return 0;
    room->driver = query(1, sizeof(ga_local_link));
    if (!owned(room->driver) || !owned(reinterpret_cast<const void*>(room->driver->connect)) ||
        !owned(reinterpret_cast<const void*>(room->driver->run)) ||
        !owned(reinterpret_cast<const void*>(room->driver->disconnect))) return 0;
    for (auto& s : room->peers) {
        s.lib = lib.lib;
        s.api = lib.api;
        s.v2 = lib.v2;
        ga_callbacks cb{&s, on_video, on_audio};
        s.core = s.api->create(&cb);
        if (!s.core) return 0;
    }
    return reinterpret_cast<jlong>(room.release());
}

JNIEXPORT jlong JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLinkPeer(JNIEnv*, jobject, jlong h, jint side) {
    if (!h || side < 0 || side > 1) return 0;
    return reinterpret_cast<jlong>(&reinterpret_cast<LinkOwner*>(h)->peers[side]);
}

JNIEXPORT jboolean JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLinkConnect(JNIEnv*, jobject, jlong h, jboolean on) {
    auto* room = reinterpret_cast<LinkOwner*>(h);
    if (!room) return JNI_FALSE;
    if (!on && room->cable) {
        room->driver->disconnect(room->cable);
        room->cable = nullptr;
    } else if (on && !room->cable) {
        room->cable = room->driver->connect(room->peers[0].core, room->peers[1].core);
    }
    return (!on || room->cable) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLinkStep(JNIEnv*, jobject, jlong h, jint a, jint b, jint penA, jint penB) {
    auto* room = reinterpret_cast<LinkOwner*>(h);
    if (!room) return GA_ERR_STATE;
    ga_input_state in[2]{};
    for (int i = 0; i < 2; ++i) {
        in[i].buttons = static_cast<uint32_t>(i ? b : a);
        int xy = i ? penB : penA;
        if (xy >= 0 && xy < 256 * 192) {
            in[i].touch_x = static_cast<int16_t>(xy % 256);
            in[i].touch_y = static_cast<int16_t>(xy / 256);
            in[i].touch_down = 1;
        }
    }
    if (room->cable) return room->driver->run(room->cable, in);
    for (int i = 0; i < 2; ++i) {
        auto& s = room->peers[i];
        int result = s.api->run_frame(s.core, &in[i]);
        if (result != GA_OK) return result;
    }
    return GA_OK;
}

JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLinkClose(JNIEnv*, jobject, jlong h) {
    delete reinterpret_cast<LinkOwner*>(h);
}
}
