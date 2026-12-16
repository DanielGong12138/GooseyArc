// SPDX-License-Identifier: GPL-3.0-only
#include "core_loader.h"

#include <android/log.h>
#include <dlfcn.h>

#include <string>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "GaRuntime", __VA_ARGS__)

namespace ga_host {

std::atomic<bool> g_core_in_use{false};

bool acquire_instance() {
    bool expected = false;
    return g_core_in_use.compare_exchange_strong(expected, true);
}

void release_instance() { g_core_in_use = false; }

int open_core_library(const char* name, OpenedCore* out) {
    if (!name || !out) return kErrLoadFailed;
    const std::string file = std::string("lib") + name + ".so";
    void* lib = dlopen(file.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!lib) {
        LOGE("dlopen %s failed: %s", file.c_str(), dlerror());
        return kErrLoadFailed;
    }
    auto get_api = reinterpret_cast<ga_core_get_api_fn>(dlsym(lib, "ga_core_get_api"));
    const ga_core_api* api = get_api ? get_api() : nullptr;
    // D-133 (gaps H-3 / H-4): the table must come from the library just opened (not from another library that exports the
    // same name), every one of its 22 entries must be set, and both version numbers must match - only then is any
    // core function called beyond info().
    auto same_lib = [&](const void* p) {
        Dl_info a{}, b{};
        return p && dladdr(reinterpret_cast<void*>(get_api), &a) && dladdr(p, &b) && a.dli_fbase == b.dli_fbase;
    };
    const bool complete = api && api->info && api->create && api->destroy && api->load_game && api->unload_game &&
        api->reset && api->get_av_info && api->run_frame && api->state_size && api->state_save && api->state_load &&
        api->save_ram_size && api->save_ram_data && api->save_ram_dirty && api->save_ram_mark_clean && api->save_ram_load &&
        api->flush_save && api->cheat_set && api->cheat_clear && api->memory_read && api->set_option;
    const bool own = complete && same_lib(api) && same_lib(reinterpret_cast<const void*>(api->info)) &&
        same_lib(reinterpret_cast<const void*>(api->create)) && same_lib(reinterpret_cast<const void*>(api->run_frame));
    if (!api || !own || api->abi_version != GA_CORE_ABI_VERSION || !api->info() || api->info()->abi_version != GA_CORE_ABI_VERSION) {
        LOGE("core %s: ABI mismatch", file.c_str());
        dlclose(lib);
        return kErrAbiMismatch;
    }
    auto query = reinterpret_cast<ga_core_query_api_fn>(dlsym(lib, "ga_core_query_api"));
    const ga_core_api_v2* ext = nullptr;
    if (query && same_lib(reinterpret_cast<const void*>(query))) {
        ext = query(GA_CORE_ABI_V2, sizeof(ga_core_api_v2));
        // A null answer means v2 was declined. Never call a malformed table.
        if (ext && (!same_lib(ext) || ext->abi_version != GA_CORE_ABI_V2 ||
                    ext->struct_size != sizeof(*ext) || ext->base_size != sizeof(*api) ||
                    ext->input_size != sizeof(ga_input_state) || ext->av_size != sizeof(ga_av_info) ||
                    ext->callbacks_size != sizeof(ga_callbacks) || ext->base != api ||
                    !same_lib(reinterpret_cast<const void*>(ext->load_game_fd)) ||
                    (ext->mic_input && !same_lib(reinterpret_cast<const void*>(ext->mic_input))) ||
                    (ext->take_rumble && !same_lib(reinterpret_cast<const void*>(ext->take_rumble))))) {
            dlclose(lib);
            return kErrAbiMismatch;
        }
    }
    void* checked = ext ? dlsym(lib, "ga_core_load_checked_fd") : nullptr;
    out->load_checked = same_lib(checked) ? reinterpret_cast<ga_load_checked_fd_fn>(checked) : nullptr;
    out->v2 = ext;
    out->lib = lib;
    out->api = api;
    return GA_OK;
}

}  // namespace ga_host
