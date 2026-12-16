// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>
#include <cstdint>
#include <memory>
#include <new>
#include <unistd.h>
#include "ga_m2m.h"

namespace {
struct Cancellation {
    JNIEnv* env;
    jobject flag;
    jmethodID get;
    static bool poll(void* ptr) {
        auto& self = *static_cast<Cancellation*>(ptr);
        return self.env->CallBooleanMethod(self.flag, self.get) || self.env->ExceptionCheck();
    }
};
}

// A live translation session owns one read-only mapping and one worker pool.
// The Kotlin session serializes generate/close on the same worker, including
// cancellation. An input, its attention state and its tokens remain per-call.
extern "C" JNIEXPORT jlong JNICALL
Java_xyz_goosegba_arc_feature_game_OfflineModel_openHandle(
        JNIEnv*, jobject, jint fd, jlong length) {
    char error[160]{};
    // The native pool caps this at four except for dense ARM64 dot-product
    // batches. Keep at least two logical CPUs outside the inference budget.
    const unsigned budget=sysconf(_SC_NPROCESSORS_ONLN)>=8 ? 6u : 2u;
    return reinterpret_cast<jlong>(ga_m2m_open_fd(fd, 0, length, budget, error, sizeof(error)));
}

extern "C" JNIEXPORT jlong JNICALL
Java_xyz_goosegba_arc_feature_game_OfflineModel_openEnglishHandle(
        JNIEnv*, jobject, jint fd, jlong offset, jlong length) {
    return reinterpret_cast<jlong>(ga_m2m_internal::openEnglish(fd,offset,length));
}

extern "C" JNIEXPORT void JNICALL
Java_xyz_goosegba_arc_feature_game_OfflineModel_closeHandle(
        JNIEnv*, jobject, jlong handle) {
    ga_m2m_close(reinterpret_cast<ga_m2m*>(handle));
}

extern "C" JNIEXPORT jintArray JNICALL
Java_xyz_goosegba_arc_feature_game_OfflineModel_generate(
        JNIEnv* env, jobject, jlong handle, jintArray input, jint target,
        jobject cancelled) {
    if (!handle || !input || !cancelled) return nullptr;
    const auto type = env->GetObjectClass(cancelled);
    if (!type) return nullptr;
    Cancellation check{env, cancelled, env->GetMethodID(type, "get", "()Z")};
    if (!check.get || Cancellation::poll(&check)) return nullptr;
    const jsize n = env->GetArrayLength(input);
    if (n < (target == 0 ? 2 : 3) || n > GA_M2M_MAX_TOKENS) return nullptr;
    jint ids[GA_M2M_MAX_TOKENS], output[GA_M2M_MAX_TOKENS];
    env->GetIntArrayRegion(input, 0, n, ids);
    if (env->ExceptionCheck()) return nullptr;
    char error[160]{};
    auto* model = reinterpret_cast<ga_m2m*>(handle);
    const int count = ga_m2m_internal::generate(model, ids, n, target, output,
            GA_M2M_MAX_TOKENS, error, sizeof(error), {Cancellation::poll, &check});
    if (count <= 0) return nullptr;
    jintArray result = env->NewIntArray(count);
    if (result) env->SetIntArrayRegion(result, 0, count, output);
    return result;
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_xyz_goosegba_arc_feature_game_OfflineModel_generateBatch(
        JNIEnv* env, jobject, jlong handle, jint target, jobjectArray inputs, jobject cancelled) {
    if (!handle || !inputs || !cancelled) return nullptr;
    constexpr int limit = ga_m2m_internal::maxBatch;
    const jsize batch = env->GetArrayLength(inputs);
    if (batch < 1 || batch > limit) return nullptr;
    const auto type = env->GetObjectClass(cancelled);
    if (!type) return nullptr;
    Cancellation check{env, cancelled, env->GetMethodID(type, "get", "()Z")};
    if (!check.get || Cancellation::poll(&check)) return nullptr;

    // Pack only valid rows for inference, keeping their original Kotlin indices.
    // Keep the two token matrices off the Java worker's native stack.
    const int slots = batch * GA_M2M_MAX_TOKENS;
    std::unique_ptr<jint[]> storage(new (std::nothrow) jint[2 * slots]);
    if (!storage) return nullptr;
    auto* ids = storage.get();
    auto* outputs = ids + slots;
    jint lengths[limit]{}, counts[limit]{};
    jsize indices[limit];
    int valid = 0;
    for (jsize i = 0; i < batch; ++i) {
        auto row = static_cast<jintArray>(env->GetObjectArrayElement(inputs, i));
        if (env->ExceptionCheck()) return nullptr;
        if (!row) continue;
        const jsize n = env->GetArrayLength(row);
        if (n >= (target == 0 ? 2 : 3) && n <= GA_M2M_MAX_TOKENS) {
            env->GetIntArrayRegion(row, 0, n, ids + valid * GA_M2M_MAX_TOKENS);
            lengths[valid] = n;
            indices[valid++] = i;
        }
        env->DeleteLocalRef(row);
        if (env->ExceptionCheck()) return nullptr;
    }
    auto* model = reinterpret_cast<ga_m2m*>(handle);
    if (valid && ga_m2m_internal::generateBatch(model, target, ids, lengths, valid,
            outputs, counts, {Cancellation::poll, &check}) != 0) return nullptr;
    if (env->ExceptionCheck() || Cancellation::poll(&check)) return nullptr;

    const auto arrayType = env->FindClass("[I");
    if (!arrayType) return nullptr;
    jobjectArray result = env->NewObjectArray(batch, arrayType, nullptr);
    if (!result) return nullptr;
    for (int i = 0; i < valid; ++i) {
        const jint n = counts[i];
        if (n <= 0 || n > GA_M2M_MAX_TOKENS) continue;
        jintArray row = env->NewIntArray(n);
        if (!row) return nullptr;
        env->SetIntArrayRegion(row, 0, n, outputs + i * GA_M2M_MAX_TOKENS);
        if (env->ExceptionCheck()) return nullptr;
        env->SetObjectArrayElement(result, indices[i], row);
        env->DeleteLocalRef(row);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}
