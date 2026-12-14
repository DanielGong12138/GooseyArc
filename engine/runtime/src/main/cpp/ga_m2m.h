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
 * The mapping is read-only. threads 0 chooses 2, otherwise limited to 1..4. */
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
#endif
#endif
