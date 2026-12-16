// SPDX-License-Identifier: GPL-3.0-only
// D-133 round 2 (gap H-5): the one way this host opens a core library and checks its table. Used by the formal path
// (jni_bridge.cpp, nativeOpen) and by the debug-only ABI probe (abi_probe.cpp), so the probe can no longer call into a
// library the formal path would refuse, and both share the single-instance rule.
#pragma once

#include "ga_core.h"
#include "ga_rom_fd.h"

#include <atomic>

namespace ga_host {

constexpr int kErrAbiMismatch = -100;
constexpr int kErrLoadFailed = -101;

/** One core instance per process (cores may keep process-wide state); set while a session or a probe holds a core. */
extern std::atomic<bool> g_core_in_use;

/** Takes the single-instance slot; false when a session or probe already holds it. */
bool acquire_instance();
void release_instance();

struct OpenedCore {
    void* lib = nullptr;
    const ga_core_api* api = nullptr;
    const ga_core_api_v2* v2 = nullptr;
    ga_load_checked_fd_fn load_checked = nullptr;
};

/**
 * dlopen("lib<name>.so", RTLD_NOW | RTLD_LOCAL), then the checks of D-133 H-3 / H-4: the table comes from that very
 * library (dladdr), all 22 entries are set, and both ABI version numbers match. Returns GA_OK and fills [out], or
 * kErrLoadFailed / kErrAbiMismatch with the library closed again (no core function beyond info() was called).
 */
int open_core_library(const char* name, OpenedCore* out);

}  // namespace ga_host
