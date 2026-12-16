/* SPDX-License-Identifier: GPL-3.0-only */
#ifndef GA_M2M_H
#define GA_M2M_H
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct ga_m2m ga_m2m;
enum {
    GA_M2M_MAX_TOKENS = 256,
    GA_M2M_INVALID = -2,
    GA_M2M_RUNTIME = -3,
    GA_M2M_LIMIT = -4
};

/* Borrowed immutable file. fd may be closed after this call. Keep file contents
 * and length stable until close. offset is absolute and need not be aligned.
 * The mapping is read-only. threads 0 chooses 2, otherwise limited to 1..4.
 * A budget >=6 also permits six for dense batches on 8+ core Android ARM64
 * devices with signed dot-product support. */
ga_m2m* ga_m2m_open_fd(int fd, int64_t offset, int64_t length, unsigned threads,
                        char* err, size_t err_cap);
ga_m2m* ga_m2m_open(const char* path, unsigned threads, char* err, size_t err_cap);

/* src = [source_language, token1, ..., eos], without padding. Output contains
 * only generated pieces, not the forced target prefix or EOS. On failure
 * ignore the output and consult err, if provided. Capacity is in tokens.
 * Calls sharing a model serialize. Never destroy while a caller is using it. */
int ga_m2m_generate(ga_m2m* model, const int32_t* src, size_t length,
                    int32_t target_lang_id, int32_t* out, size_t capacity,
                    char* err, size_t err_cap);
void ga_m2m_close(ga_m2m* model);

#ifdef __cplusplus
}

// Private JNI path. Poll only on the caller's thread between completed batches.
namespace ga_m2m_internal {
// JNI may submit this many rows at once. The native model decides whether
// to run them together or in smaller, memory-bounded groups.
constexpr int maxBatch = 24;
__attribute__((visibility("hidden")))
ga_m2m* openEnglish(int fd,int64_t offset,int64_t length);
struct Stop {
    bool (*poll)(void*);
    void* context;
    bool operator()() const { return poll && poll(context); }
};
__attribute__((visibility("hidden")))
int generate(ga_m2m* model, const int32_t* src, size_t length, int32_t target,
             int32_t* out, size_t cap, char* err, size_t err_cap, Stop stop);
// One target per batch. Inputs and outputs are [batch][GA_M2M_MAX_TOKENS].
// A negative result invalidates the entire batch. Otherwise counts[i] is the
// number of pieces for row i, zero for empty, or a negative per-row error.
__attribute__((visibility("hidden")))
int generateBatch(ga_m2m* model, int target, const int32_t* inputs, const int32_t* lengths,
                         int batch, int32_t* outputs, int32_t* counts, Stop stop);
}
#endif
#endif
