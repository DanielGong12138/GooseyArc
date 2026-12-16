/*
 * Copyright (C) 2021 Ben Smith
 *
 * This software may be modified and distributed under the terms
 * of the MIT license.  See the LICENSE file for details.
 * Modified 2026-12-15 by Little Goosey under MIT. See ../CHANGES.md.
 */
#ifndef BINJNES_CARTDB_H_
#define BINJNES_CARTDB_H_

#include "common.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef enum {
  SYSTEM_NTSC,
  SYSTEM_PAL,
  SYSTEM_DENDY,
} System;

typedef enum {
  MIRROR_NONE = 0,
  MIRROR_SINGLE_0 = 0,
  MIRROR_SINGLE_1 = 1,
  MIRROR_VERTICAL = 2,
  MIRROR_HORIZONTAL = 3,
  MIRROR_FOUR_SCREEN = 4,
} Mirror;

#ifdef __cplusplus
}
#endif

#endif /* BINJNES_CARTDB_H_ */
