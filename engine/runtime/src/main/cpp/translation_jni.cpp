// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <memory>
#include "ga_m2m.h"

extern "C" JNIEXPORT jintArray JNICALL
Java_xyz_goosegba_arc_feature_game_OfflineModel_generate(
        JNIEnv* env, jobject, jint fd, jlong offset, jlong length, jintArray input, jint target) {
    if (!input) return nullptr;
    const jsize n = env->GetArrayLength(input);
    if (n < 3 || n > GA_M2M_MAX_TOKENS) return nullptr;
    jint ids[GA_M2M_MAX_TOKENS], output[GA_M2M_MAX_TOKENS];
    env->GetIntArrayRegion(input, 0, n, ids);
    if (env->ExceptionCheck()) return nullptr;
    // A call owns its mapping and workers. No native pointers survive a game change.
    char error[160]{};
    std::unique_ptr<ga_m2m, decltype(&ga_m2m_close)> model(
        ga_m2m_open_fd(fd, offset, length, 2, error, sizeof(error)), ga_m2m_close);
    if (!model) return nullptr;
    const int count = ga_m2m_generate(model.get(), ids, n, target, output,
                                      GA_M2M_MAX_TOKENS, error, sizeof(error));
    if (count <= 0) return nullptr;
    jintArray result = env->NewIntArray(count);
    if (result) env->SetIntArrayRegion(result, 0, count, output);
    return result;
}
