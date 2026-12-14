/* SPDX-License-Identifier: GPL-3.0-only */
#pragma once
#include "ga_core.h"

/* Optional local pair owner. The host holds the same exclusive process slot
 * as a single session. Both loaded boards must outlive the connection and all
 * calls run serially on its owning thread. No pointers to user storage. */
#ifdef __cplusplus
extern "C" {
#endif
typedef struct {
    void* (*connect)(ga_core*, ga_core*);
    int (*run)(void*, const ga_input_state inputs[2]);
    void (*disconnect)(void*);
} ga_local_link;
typedef const ga_local_link* (*ga_link_query_fn)(uint32_t, uint32_t);
GA_EXPORT const ga_local_link* ga_query_local_link(uint32_t version, uint32_t size);
#ifdef __cplusplus
}
#endif
