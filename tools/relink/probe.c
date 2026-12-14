// SPDX-License-Identifier: GPL-3.0-only
// Diagnostic only. Uses the actual product adapters, ABI v2 and isolated fixture fds.
#define _GNU_SOURCE
#include "ga_core.h"
#include <dlfcn.h>
#include <jni.h>
#include <stdlib.h>
#include <string.h>

enum { CAP = 96000, FRAMES = 90 };
typedef struct {
    size_t frames;
    int overflow;
    int16_t samples[CAP * 2];
} capture;

static void receive(void* arg, const int16_t* stereo, size_t frames) {
    capture* c = arg;
    if (!stereo || frames > CAP - c->frames) {
        c->overflow = 1;
        return;
    }
    memcpy(c->samples + 2*c->frames, stereo, 2*frames*sizeof(*stereo));
    c->frames += frames;
}

JNIEXPORT jshortArray JNICALL
Java_org_gooseyarc_relink_Probe_render(JNIEnv* env, jclass cls, jboolean nds, jint fd, jlong bytes, jintArray stats) {
    (void)cls;
    if (!stats || (*env)->GetArrayLength(env, stats) != 2) return NULL;
    void* so = dlopen(nds ? "libga_melonds.so" : "libga_mgba.so", RTLD_NOW | RTLD_LOCAL);
    if (!so) return NULL;
    ga_core_query_api_fn query = (ga_core_query_api_fn)dlsym(so, "ga_core_query_api");
    typedef unsigned long long (*counter_fn)(void);
    counter_fn count = (counter_fn)dlsym(so, "ga_relink_calls");
    const ga_core_api_v2* v2 = query ? query(GA_CORE_ABI_V2, sizeof(ga_core_api_v2)) : NULL;
    const ga_core_api* api = v2 ? v2->base : NULL;
    ga_core* core = NULL;
    capture* out = calloc(1, sizeof(*out));
    ga_callbacks cb = { out, NULL, receive };
    ga_input_state input = {0};
    ga_av_info av = {0};
    jshortArray pcm = NULL;
    int loaded = 0;
    if (!api || !out || !v2->load_game_fd || strcmp(api->info()->id, nds ? "melonds" : "mgba")) goto end;
    if (count) {
        Dl_info entry, symbol;
        if (!dladdr((void*)query, &entry) || !dladdr((void*)count, &symbol) ||
            entry.dli_fbase != symbol.dli_fbase || count() != 0) goto end;
    }
    core = api->create(&cb);
    if (!core || v2->load_game_fd(core, fd, bytes) != GA_OK) goto end;
    loaded = 1;
    api->get_av_info(core, &av);
    if (av.sample_rate != 48000.0) goto end;
    for (int i=0; i<FRAMES; ++i) {
        if (api->run_frame(core, &input) != GA_OK) goto end;
    }
    if (out->overflow || out->frames < 48000 || (count && !count())) goto end;
    jint metrics[] = { FRAMES, count ? (jint)count() : -1 };
    (*env)->SetIntArrayRegion(env, stats, 0, 2, metrics);
    if ((*env)->ExceptionCheck(env)) goto end;
    pcm = (*env)->NewShortArray(env, out->frames * 2);
    if (pcm) (*env)->SetShortArrayRegion(env, pcm, 0, out->frames * 2, out->samples);
end:
    if (loaded) api->unload_game(core);
    if (core) api->destroy(core);
    free(out);
    dlclose(so);
    return pcm;
}
