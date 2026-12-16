/*
 * Copyright (C) 2021 Ben Smith
 *
 * This software may be modified and distributed under the terms
 * of the MIT license.  See the LICENSE file for details.
 * Modified 2026-12-15 and 2026-12-16 by Little Goosey under MIT. See ../CHANGES.md.
 */
#include <assert.h>
#include <inttypes.h>
#include <string.h>
#include <stdio.h>
#include <stdlib.h>

#include "emulator.h"

#define LOGLEVEL 0

#if LOGLEVEL >= 1
#define LOG(...) printf(__VA_ARGS__)
#else
#define LOG(...) (void)0
#endif

#if LOGLEVEL >= 2
#define DEBUG(...) printf(__VA_ARGS__)
#else
#define DEBUG(...) (void)0
#endif

/* Additional samples so the AudioBuffer doesn't overflow. This could happen
 * because the audio buffer is updated at the granularity of an instruction, so
 * the most extra frames that could be added is equal to the Apu tick count
 * of the slowest instruction. */
#define AUDIO_BUFFER_EXTRA_FRAMES 256
#define DIV_CEIL(numer, denom) (((numer) + (denom) - 1) / (denom))
#define VALUE_WRAPPED(X, MAX) \
  (UNLIKELY((X) >= (MAX) ? ((X) -= (MAX), true) : false))

typedef Emulator E;
typedef EmulatorConfig EConfig;
typedef EmulatorEvent EEvent;
typedef EmulatorInit EInit;

static void cpu_step(E *e);
static void ppu_sync(E *e, const char*);
static void apu_sync(E *e);
static void spr_step(E *e, Ticks);

static const u8 s_opcode_bits[781+1+7+7+514+4], s_dmc_stall[127];
static const u16 s_opcode_loc[256];

// See s_opcode_bits below
#define STEP_CPU_DECODE 781
#define STEP_CALLVEC (STEP_CPU_DECODE + 1)
#define STEP_RESET (STEP_CALLVEC + 7)
#define STEP_OAMDMA (STEP_RESET + 7)
#define STEP_DMC (STEP_OAMDMA + 514)

// Scheduler stuff /////////////////////////////////////////////////////////////

static const char* s_sched_names[] = {
    "event", "run until", "frame irq",  "dmc fetch",
    "reset", "nmi",       "mapper irq",
};
_Static_assert(ARRAY_SIZE(s_sched_names) == SCHED_COUNT, "s_sched_names count mismatch");

static void sched_init(E* e) {
  for (int i = 0; i < SCHED_COUNT; ++i) {
    e->s.sc.when[i] = ~0;
  }
  e->s.sc.next = ~0;
}

static void sched_update_next(E* e) {
  u64 next = ~0;
  for (int i = 0; i < SCHED_COUNT; ++i) {
    next = MIN(next, e->s.sc.when[i]);
  }
  e->s.sc.next = next;
}

static void sched_at(E* e, Sched sched, u64 cy, const char* reason) {
  assert(cy != ~0ull);
  if (cy < e->s.cy) {
    printf("%s: (%s) Expected cy >= e->s.cy (%" PRIu64 " >= %" PRIu64 ")\n",
           __func__, reason, cy, e->s.cy);
    fflush(stdout);
    e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
  }
#if 0
  printf("%s: '%s' (%s) at %"PRIu64"\n", __func__, s_sched_names[sched], reason, cy);
  fflush(stdout);
#endif
  e->s.sc.when[sched] = cy;
  DEBUG("    [%" PRIu64 "] sched %s at %" PRIu64 " (%s)\n", e->s.cy,
        s_sched_names[sched], cy, reason);
  sched_update_next(e);
}

static void sched_clear(E* e, Sched sched) {
  u64 prev = e->s.sc.when[sched];
  e->s.sc.when[sched] = ~0;
  sched_update_next(e);
}

static inline u32 ppu_dot(E* e) { return e->s.p.state % 341; }
static inline u32 ppu_line(E* e) { return e->s.p.state / 341; }

static void sched_occurred(E* e, Sched sched, Ticks cy) {
#if 0
  printf("%s: '%s' occurred at %" PRIu64 "\n", __func__, s_sched_names[sched], cy);
#endif
  if (e->s.sc.when[sched] - cy > e->ppu_divider) {
    fprintf(stderr,
            "!!! Prediction too late '%s' [%u:%u] (predicted: %" PRIu64
            " actual: %" PRIu64 " diff: %" PRId64 ").\n",
            s_sched_names[sched], ppu_dot(e), ppu_line(e), e->s.sc.when[sched],
            cy, cy - e->s.sc.when[sched]);
    fflush(stdout);
    e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
  }
  sched_clear(e, sched);
}

static void sched_run(E* e) {
  S* s = &e->s;
  u64 next_cpu_cy = s->c.cy + e->cpu_divider - s->c.cy % e->cpu_divider;
  assert(e->s.c.cy % e->cpu_divider == 0);
  assert(next_cpu_cy % e->cpu_divider == 0);
  while (next_cpu_cy < s->sc.next) {
    s->c.cy = s->cy = next_cpu_cy;
    next_cpu_cy += e->cpu_divider;
    cpu_step(e);
    /* A CPU read of PPUSTATUS may synchronize the PPU and cross the
     * frame boundary before the predicted scheduler tick. Stop here
     * instead of advancing partway into the next frame/audio buffer. */
    if (s->event) return;
  }
  s->cy = s->sc.next;
  if (s->sc.when[SCHED_NMI] == s->cy ||
      s->sc.when[SCHED_EVENT] == s->cy ||
      s->sc.when[SCHED_MAPPER_IRQ] == s->cy) {
    ppu_sync(e, "sched_run");
    if(s->sc.when[SCHED_NMI] == s->cy) {
      printf("!!! ppu_sync() didn't reschedule: nmi => %" PRIu64
             " (pstate=%u) [%3u:%3u]\n",
             s->cy, s->p.state, ppu_dot(e), ppu_line(e));
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
    }
    if(s->sc.when[SCHED_EVENT] == s->cy) {
      printf("!!! ppu_sync() didn't reschedule: event => %" PRIu64
             " (pstate=%u) [%3u:%3u]\n",
             s->cy, s->p.state, ppu_dot(e), ppu_line(e));
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
    }
    if(s->sc.when[SCHED_MAPPER_IRQ] == s->cy) {
      printf("!!! ppu_sync() didn't reschedule: mapper irq => %" PRIu64
             " (pstate=%u) [%3u:%3u]\n",
             s->cy, s->p.state, ppu_dot(e), ppu_line(e));
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
    }
  }
  if (s->sc.when[SCHED_DMC_FETCH] == s->cy ||
      s->sc.when[SCHED_FRAME_IRQ] == s->cy) {
    apu_sync(e);
    if(s->sc.when[SCHED_DMC_FETCH] == s->cy) {
      printf("!!! apu_sync() didn't reschedule: fetch => %" PRIu64
             " (astate=%u seq=%u timer=%u dmcbufstate=%u)\n",
             s->cy, s->a.state, s->a.seq.au16[4], s->a.timer.au16[4],
             s->a.dmcbufstate);
      sched_clear(e, SCHED_DMC_FETCH);
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
    }
    if(s->sc.when[SCHED_FRAME_IRQ] == s->cy) {
      printf("!!! apu_sync() didn't reschedule: frame irq => %" PRIu64
             " (astate=%u)\n", s->cy, s->a.state);
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
    }
  }
  if (s->sc.when[SCHED_RESET_CHANGE] <= s->cy) {
    sched_clear(e, SCHED_RESET_CHANGE);
    e->s.event |= EMULATOR_EVENT_RESET_CHANGE;
  }
  for (int i = 0; i < SCHED_COUNT; ++i) {
    if (s->sc.when[i] < s->cy) {
      printf("!!! Prediction too early '%s' [%u:%u] (predicted: %" PRIu64
             " but didn't occur).\n",
             s_sched_names[i], ppu_dot(e), ppu_line(e), s->sc.when[i]);
      sched_clear(e, i);
      fflush(stdout);
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return;
    }
  }
}

// PPU stuff ///////////////////////////////////////////////////////////////////

static const u32 s_ppu_num_lines[] = {
  [SYSTEM_NTSC] = 262,
  [SYSTEM_PAL] = 312,
  [SYSTEM_DENDY] = 312,
};

static inline u8 reverse(u8 b) {
  u8 out = 0;
  for (unsigned i = 0; i < 8; ++i) out = (out << 1) | ((b >> i) & 1);
  return out;
}

static inline u16 reverse_interleave(u8 h, u8 l) {
  u16 out = 0;
  for (unsigned i = 0; i < 8; ++i)
    out = (out << 2) | (((h >> i) & 1) << 1) | ((l >> i) & 1);
  return out;
}

static inline u32 interleave2(u16 h, u16 l) {
  u32 result = 0;
  for (int i = 0; i < 16; i += 2) {
    result |= (((u32)l << i) & (3u << (2 * i))) | (((u32)h << (i + 2)) & (0xcu << (2 * i)));
  }
  return result;
}

static inline u8 chr_read(E *e, u8 *map[16], u16 addr, Ticks cy, bool from_cpu) {
  u8 result = map[(addr >> 10) & 0xf][addr & 0x3ff];
  if (e->mapper_on_chr_read)
    e->mapper_on_chr_read(e, addr, cy, from_cpu);
  return result;
}

static inline u8 nt_read(E *e, u16 addr, Ticks cy, bool from_cpu) {
  if (e->mapper_on_ppu_addr_updated)
    e->mapper_on_ppu_addr_updated(e, addr, cy, from_cpu);
  return e->ppu_map[(addr >> 10) & 0xf][addr & 0x3ff];
}

static u8 ppu_read(E *e, u16 addr) {
  u8 result = e->s.p.readbuf, buffer = 0xff;
  switch ((addr >> 10) & 15) {
    case 0: case 1: case 2: case 3:   // 0x0000..0x0fff
    case 4: case 5: case 6: case 7:   // 0x1000..0x1fff
      buffer = chr_read(e, e->ppu_map, addr, e->s.cy, true);
      break;

    case 15:
      if (addr >= 0x3f00) {
        // Palette ram. Return palette entry directly, but buffer the nametable
        // byte below.
        result = e->s.p.palram[addr & 0x1f];
      }
      // Fallthrough.
    case 8: case 9: case 10: case 11:  // 0x2000..0x2fff
    case 12: case 13: case 14:         // 0x3000..0x3bff
      buffer = nt_read(e, addr, e->s.cy, true);
      break;
  }
  e->s.p.readbuf = buffer;
  return result;
}

static void update_palette(E *e) {
  u8 mask = e->s.p.ppumask & 1 ? 0x30 : 0x3f;
  for (int addr = 0; addr < 32; ++addr) {
    e->s.p.palette[addr] =
        e->s.p.emphasis | (e->s.p.palram[addr & 3 ? addr : 0] & mask);
  }
}

static void ppu_write(E *e, u16 addr, u8 val) {
  if (e->mapper_on_ppu_addr_updated)
    e->mapper_on_ppu_addr_updated(e, addr, e->s.cy, true);
  switch ((addr >> 10) & 15) {
    case 0: case 1: case 2: case 3:   // 0x0000..0x0fff
    case 4: case 5: case 6: case 7:   // 0x1000..0x1fff
      e->ppu_map_write[(addr >> 10) & 15][addr & 0x3ff] = val;
      break;

    case 15:
      if (addr >= 0x3f00) {
        // Palette ram.
        u8 *palram = e->s.p.palram;
        val &= 0x3f; addr &= 0x1f;
        palram[addr] = val;
        if ((addr & 3) == 0) {
          palram[addr ^ 0x10] = val;
        }
        update_palette(e);
        break;
      }
      // Fallthrough.
    case 8: case 9: case 10: case 11:  // 0x2000..0x2fff
    case 12: case 13: case 14:         // 0x3000..0x3bff
      e->ppu_map_write[(addr >> 10) & 15][addr & 0x3ff] = val;
      DEBUG("     [%" PRIu64 "] ppu_write(%04x) = %02x (%3u:%3u)\n", e->s.cy,
            addr, val, ppu_dot(e), ppu_line(e));
      break;
  }
}

static inline void read_ntb(E *e, Ticks cy) {
  e->s.p.ntb = nt_read(e, 0x2000 | (e->s.p.v & 0xfff), cy, false);
}

static inline void read_atb(E *e, Ticks cy) {
  u8 atb1;
  u16 v = e->s.p.v;
  if (e->s.m.is_mmc5_ex_attr_mode) {
    // TODO: This address is arbitrary, what is the real address put on the bus
    // in this case?
    u16 addr = 0x800 + (v & 0x3ff);
    atb1 = e->s.p.ram[addr] >> 6;
    if (e->mapper_on_ppu_addr_updated)
      e->mapper_on_ppu_addr_updated(e, addr, cy, false);
  } else {
    u16 at = 0x23c0 | (v & 0xc00) | ((v >> 4) & 0x38) | ((v >> 2) & 7);
    int shift = (((v >> 5) & 2) | ((v >> 1) & 1)) * 2;
    atb1 = (nt_read(e, at, cy, false) >> shift) & 3;
  }
  u8 atb2 = (atb1 << 2) | atb1;
  u8 atb4 = (atb2 << 4) | atb2;
  e->s.p.atb = (atb4 << 8) | atb4;
}

static inline u8 read_ptb(E *e, u8 addend, Ticks cy) {
  u16 addr = (((e->s.p.ppuctrl << 8) & 0x1000) | (e->s.p.ntb << 4) |
              (e->s.p.v >> 12)) +
             addend;
  if (e->s.m.is_mmc5_ex_attr_mode) {
    u8 exbyte = e->s.p.ram[(2 << 10) + (e->s.p.v & 0x3ff)];
    u8 bank = exbyte & 0x3f & (e->ci.chr4k_banks - 1);
    if (e->mapper_on_ppu_addr_updated)
      e->mapper_on_ppu_addr_updated(e, addr, cy, false);
    return e->ppu_bg_map[(addr >> 10) & 0x3][(bank << 12) + (addr & 0x3ff)];
  }
  return chr_read(e, e->ppu_bg_map, addr, cy, false);
}

static inline void ppu_t_to_v(P *p, u16 mask) {
  p->v = (p->v & ~mask) | (p->t & mask);
}

static inline void inch(P *p) {
  p->v = (p->v & 0x1f) == 31 ? (p->v & ~0x1f) ^ 0x0400 : p->v + 1;
}

static inline void incv(P* p) {
  p->v = ((p->v & 0x7000) != 0x7000) ? p->v + 0x1000 // fine y++
       : ((p->v & 0x3e0) == 0x3a0)   ? (p->v & ~0x73e0) ^ 0x800
       : ((p->v & 0x3e0) == 0x3e0)   ? (p->v & ~0x73e0)
       : (p->v & ~0x73e0) | ((p->v + 0x20) & 0x3e0);
}

static void shift_bg(E *e) { e->s.p.bgatshift >>= 4; }

static inline u8 scanx(P* p) { return p->fbidx & 255; }
static inline u8 scany(P* p) { return p->fbidx >> 8; }

static void shift_en(E *e) {
  P* p = &e->s.p;
  u8 palidx = p->bgatshift & p->bgmask;
  p->bgatshift >>= 4;

  // Decrement inactive counters. Active counters are always 0.
  Spr* spr = &p->spr;
  if (spr->any_active) {
    u8x16 active = v128_eqz_u8(spr->counter);
    spr->counter = v128_add_u8(spr->counter, v128_not(active));

    if (v128_any_true(active) && (p->ppumask & 0x10)) {  // Show sprites.
      assert(scany(p) != 0);
      u8x16 shift = spr->shift;
      spr->shift = v128_blendv(shift, v128_srl_u8(shift, 1), active);

      // Find first non-zero sprite, if any. Check only the low bit of the lane
      // (the pixel that might be drawn).
      u64x2 non0x2 = v128_and(shift, v128_and(active, v128_bcast_u8(1)));
      u64 non0 = non0x2.au64[0] | non0x2.au64[1];
      if (non0) {
        // Sprite 0 hit only occurs:
        //  * When sprite and background are both enabled
        //  * When sprite and background pixel are both opaque
        //  * When pixel is not masked (x=0..7 when ppuctrl:{1,2}==0)
        //  * When x!=255
        //  * (sprite priority doesn't matter)
        u8 bgpx = palidx & 3;
        if ((non0 & spr->spr0mask) && bgpx && scanx(p) != 255) {
          DEBUG("[%3u:%3u] sprite0\n", ppu_dot(e), ppu_line(e));
          p->ppustatus |= 0x40;
        }

        // Check if sprite is on transparent BG pixel, or has priority.
        if (!bgpx || (non0 & (-non0) & spr->pri)) {
          int sidx = ctzll(non0) >> 3;
          palidx = spr->pal.au8[sidx] | ((shift.au8[sidx + 8] & 1) << 1) |
                   (shift.au8[sidx] & 1);
        }
      }
    }
  }

  if (p->fbidx >= SCREEN_WIDTH * SCREEN_HEIGHT) { e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return; }
  e->frame_buffer[p->fbidx++] = p->palette[palidx];
}

static void shift_dis(E *e) {
  P* p = &e->s.p;
  if (p->fbidx >= SCREEN_WIDTH * SCREEN_HEIGHT) { e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; return; }
  e->frame_buffer[p->fbidx++] =
      p->emphasis | p->palram[(p->v & 0xff00) == 0x3f00 ? p->v & 0x1f : 0];
}

static inline void reload(E *e, bool col0) {
  P* p = &e->s.p;
  u32 shamt = p->x * 2;
  u32 bgmask = ~(!(p->ppumask & 2) && col0 ? 0xffffu : 0u) << shamt;
  p->bgshift =
      (((u32)reverse_interleave(p->ptbh, p->ptbl) << 16) | (p->bgshift >> 16)) &
      bgmask;
  p->atshift = ((u32)p->atb << 16) | (p->atshift >> 16);
  p->bgatshift = interleave2(p->atshift >> shamt, p->bgshift >> shamt);
}

static inline void sprclear(E *e) {
  P* p = &e->s.p;
  Spr* spr = &p->spr;
  memset(p->oam2, 0xff, sizeof(p->oam2));
  spr->spr0 = false;
  spr->any_active = spr->next_any_active;
  spr->next_any_active = false;
}

static inline void spreval(E *e) {
  Spr* spr = &e->s.p.spr;
  spr->state = 1;
  spr->s = spr->d = 0;
}

static inline void sprfetch(E* e, Ticks cy) {
  Spr* spr = &e->s.p.spr;
  spr->state = 18;
  spr->s = 0;
}

static void sched_at_ppu(E* e, Sched sched, u32 dot, u32 line, Ticks cy,
                         bool from_cpu, const char* reason) {
  P* p = &e->s.p;
  u32 state = line * 341 + dot;
  int next_state = state - p->state;
  bool will_skip_cycle = false;
  if (next_state == 0 && e->s.sc.when[sched] != ~0ull) {
    DEBUG("    [%" PRIu64
          "] sched_at_ppu %s next_state == 0 and when[sched]=%" PRIu64
          " (state=%u)\n",
          cy, s_sched_names[sched], e->s.sc.when[sched], p->state);
    return;
  }
  if (next_state <= 0 || p->state == 0) {
    if (next_state < 0 || (next_state == 0 && !from_cpu)) {
      next_state += 341 * s_ppu_num_lines[e->ci.system];
    }
    will_skip_cycle =
        e->ci.system == SYSTEM_NTSC && !(p->frame & 1) &&
        !(e->s.p.ppumask & 0x18) ==
            (p->state >= 89341 && e->s.p.toggled_rendering_near_skipped_cycle);
    next_state -= will_skip_cycle;
  }
  Ticks next_cy = cy + (next_state + 1) * e->ppu_divider;
  DEBUG("    [%" PRIu64 "] sched_at_ppu %s for %" PRIu64
        " (state=%u skip=%u) diff=%u (%s)\n",
        cy, s_sched_names[sched], next_cy, p->state, will_skip_cycle,
        next_state, reason);
  sched_at(e, sched, next_cy, reason);
}

static void sched_next_nmi(E* e, Ticks cy, bool from_cpu, const char* reason) {
  sched_at_ppu(e, SCHED_NMI, 1, 241, cy, from_cpu, reason);
}

static void sched_next_frame(E* e, Ticks cy, bool from_cpu,
                             const char* reason) {
  sched_at_ppu(e, SCHED_EVENT, 2, 241, cy, from_cpu, reason);
}

static void ppu1(E *e, Ticks cy) {
  DEBUG("(%" PRIu64 "): ppustatus cleared\n", cy);
  e->s.p.ppustatus = 0;
}
static void ppu2(E *e, Ticks cy) {
  if (!e->s.c.read_input) {
    e->s.c.lag_frames++;
  }
  e->s.c.read_input = false;
  e->s.event |= EMULATOR_EVENT_NEW_FRAME;
  sched_occurred(e, SCHED_EVENT, cy);
#if 0
  static Ticks last_frame = 0;
  printf("(%" PRIu64 "): [#%u] ppustatus = %02x (%" PRIu64 ")\n", e->s.cy,
         e->s.p.frame, e->s.p.ppustatus, e->s.cy - last_frame);
  last_frame = e->s.cy;
#endif
  sched_next_frame(e, cy, false, "new frame");
#if 0
  printf("(%" PRIu64 "): [#%u] ppustatus = %02x\n", cy, e->s.p.frame,
        e->s.p.ppustatus);
#endif
}
static void ppu3(E *e, Ticks cy) {
  e->s.p.nmi_cy = cy;
  e->s.p.ppustatus |= 0x80;
  if (e->s.p.ppuctrl & 0x80) {
    e->s.c.req_nmi = true;
#if 0
    static Ticks last_nmi = 0;
    printf(
        "[%" PRIu64
        "] sched occurred (state=%u, ppumask=%02x, trns=%u) diff=%" PRIu64
        "\n",
        cy, e->s.p.state, e->s.p.ppumask,
        e->s.p.toggled_rendering_near_skipped_cycle, cy - last_nmi);
    last_nmi = cy;
#endif
    sched_occurred(e, SCHED_NMI, cy);
    sched_next_nmi(e, cy, false, "nmi occurred");
    DEBUG("     [%" PRIu64 "] NMI\n", cy);
  }
}
static void ppu4(E *e, Ticks cy) { inch(&e->s.p); }
static void ppu5(E *e, Ticks cy) { inch(&e->s.p); shift_bg(e); }
static void ppu6(E *e, Ticks cy) { inch(&e->s.p); shift_en(e); spr_step(e, cy); }
static void ppu7(E *e, Ticks cy) { inch(&e->s.p); incv(&e->s.p); }
static void ppu8(E *e, Ticks cy) { inch(&e->s.p); incv(&e->s.p); shift_en(e); spr_step(e, cy); }
static void ppu9(E *e, Ticks cy) { e->s.p.ptbh = read_ptb(e, 8, cy); }
static void ppu10(E *e, Ticks cy) { e->s.p.ptbh = read_ptb(e, 8, cy); shift_bg(e); }
static void ppu11(E *e, Ticks cy) { e->s.p.ptbh = read_ptb(e, 8, cy); shift_en(e); spr_step(e, cy); }
static void ppu12(E *e, Ticks cy) { e->s.p.ptbl = read_ptb(e, 0, cy); }
static void ppu13(E *e, Ticks cy) { e->s.p.ptbl = read_ptb(e, 0, cy); shift_bg(e); }
static void ppu14(E *e, Ticks cy) { e->s.p.ptbl = read_ptb(e, 0, cy); shift_en(e); spr_step(e, cy); }
static void ppu15(E *e, Ticks cy) { e->s.p.state = -1; }
static void ppu16(E *e, Ticks cy) { read_atb(e, cy); }
static void ppu17(E *e, Ticks cy) { read_atb(e, cy); shift_bg(e); }
static void ppu18(E *e, Ticks cy) { read_atb(e, cy); shift_en(e); spr_step(e, cy); }
static void ppu19(E *e, Ticks cy) { read_ntb(e, cy); }
static void ppu20(E *e, Ticks cy) { read_ntb(e, cy); shift_bg(e); reload(e, false); }
static void ppu21(E *e, Ticks cy) { read_ntb(e, cy); shift_en(e); reload(e, false); spr_step(e, cy); }
static void ppu23(E *e, Ticks cy) { shift_bg(e); }
static void ppu24(E *e, Ticks cy) { shift_dis(e); }
static void ppu25(E *e, Ticks cy) { shift_dis(e); sprfetch(e, cy); spr_step(e, cy); }
static void ppu26(E *e, Ticks cy) { shift_en(e); reload(e, false); sprfetch(e, cy); spr_step(e, cy); ppu_t_to_v(&e->s.p, 0x041f); }
static void ppu27(E *e, Ticks cy) { shift_en(e); spr_step(e, cy); }
static void ppu28(E *e, Ticks cy) { spr_step(e, cy); }
static void ppu29(E *e, Ticks cy) { spr_step(e, cy); ppu_t_to_v(&e->s.p, 0x7be0); }
static void ppu30(E *e, Ticks cy) { sprclear(e); }
static void ppu31(E *e, Ticks cy) {
  sprclear(e);
  DEBUG("(%" PRIu64 "): [#%u] ppustatus = 0 (odd=%u)\n", cy, e->s.p.frame,
        !(e->s.p.frame & 1));
  e->s.p.fbidx = 0;
  e->s.p.frame++;
  if (e->ci.system == SYSTEM_NTSC && (e->s.p.frame & 1) &&
      !(e->s.p.ppumask & 0x18) == e->s.p.toggled_rendering_near_skipped_cycle) {
    DEBUG("(%" PRIu64 "): skipping cycle\n", cy);
    if (++e->s.p.state >= 341u * s_ppu_num_lines[e->ci.system]) {
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE;
      return;
    }
    PPUStepFunc f = e->ppu_steps[e->s.p.state * 2 + e->s.p.enabled];
    e->s.p.enabled = e->s.p.next_enabled;
    if (f) f(e, cy);
  }
  e->s.p.toggled_rendering_near_skipped_cycle = false;
}
static void ppu32(E *e, Ticks cy) { sprfetch(e, cy); spr_step(e, cy); }
static void ppu33(E *e, Ticks cy) { sprfetch(e, cy); spr_step(e, cy); ppu_t_to_v(&e->s.p, 0x041f); }
static void ppu34(E *e, Ticks cy) { spreval(e); inch(&e->s.p); shift_en(e); spr_step(e, cy); }
static void ppu35(E *e, Ticks cy) { spreval(e); shift_dis(e); }

static void ppu37(E *e, Ticks cy) { shift_en(e); }
static void ppu38(E *e, Ticks cy) { read_atb(e, cy); shift_en(e); }
static void ppu39(E *e, Ticks cy) { e->s.p.ptbl = read_ptb(e, 0, cy); shift_en(e); }
static void ppu40(E *e, Ticks cy) { e->s.p.ptbh = read_ptb(e, 8, cy); shift_en(e); }
static void ppu41(E *e, Ticks cy) { inch(&e->s.p); shift_en(e); }
static void ppu42(E *e, Ticks cy) { read_ntb(e, cy); shift_en(e); reload(e, false); }
static void ppu43(E *e, Ticks cy) { read_ntb(e, cy); shift_bg(e); reload(e, true); }

static void init_ppu_steps(E* e) {
  static const u8 s_lines_shared[] = {
      4, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
      3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3,
  };
  static const u8 s_lines_dendy[] = {
      0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
      0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
      0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2,
  };
  static const u8 s_lines_ntsc[] = {
      0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2,
  };
  static const u8 s_lines_pal[] = {
      0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
      0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
      0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2,
  };
  static const u8* s_system_lines[] = {
      [SYSTEM_NTSC] = s_lines_ntsc,
      [SYSTEM_PAL] = s_lines_pal,
      [SYSTEM_DENDY] = s_lines_dendy,
  };
  static const u8 s_steps[][341] = {
      {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
      {0, 3, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
       0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
      {0,  19, 1,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19,
       0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16,
       0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12,
       0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,
       4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19,
       0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16,
       0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12,
       0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,
       4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19,
       0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16,
       0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12,
       0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,
       4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19,
       0,  16, 0,  12, 0,  9,  4,  19, 0,  16, 0,  12, 0,  9,  4,  19, 0,  16,
       0,  12, 0,  9,  7,  33, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 29, 29, 29, 29, 29, 29, 29,
       29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 29, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 19, 23, 17,
       23, 13, 23, 10, 5,  20, 23, 17, 23, 13, 23, 10, 5,  43, 0,  19, 15},
      {30, 19, 37, 38, 37, 39, 37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 41, 42,
       37, 38, 37, 39, 37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 41, 42, 37, 38,
       37, 39, 37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 41, 42, 37, 38, 37, 39,
       37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 34, 21, 27, 18, 27, 14, 27, 11,
       6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21,
       27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18,
       27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14,
       27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11,
       6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21,
       27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18,
       27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14,
       27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11,
       6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21,
       27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18,
       27, 14, 27, 11, 8,  26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 19, 23, 17,
       23, 13, 23, 10, 5,  20, 23, 17, 23, 13, 23, 10, 5,  43, 0,  19, 0},
      {31, 19, 37, 38, 37, 39, 37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 41, 42,
       37, 38, 37, 39, 37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 41, 42, 37, 38,
       37, 39, 37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 41, 42, 37, 38, 37, 39,
       37, 40, 41, 42, 37, 38, 37, 39, 37, 40, 34, 21, 27, 18, 27, 14, 27, 11,
       6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21,
       27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18,
       27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14,
       27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11,
       6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21,
       27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18,
       27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14,
       27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11,
       6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21,
       27, 18, 27, 14, 27, 11, 6,  21, 27, 18, 27, 14, 27, 11, 6,  21, 27, 18,
       27, 14, 27, 11, 8,  26, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28,
       28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 19, 23, 17,
       23, 13, 23, 10, 5,  20, 23, 17, 23, 13, 23, 10, 5,  43, 0,  19, 0},
  };
  static const PPUStepFunc s_funcs[] = {
      // Enabled
      NULL,   &ppu1,  &ppu2,  &ppu3,  &ppu4,  &ppu5,  &ppu6,  &ppu7,  &ppu8,
      &ppu9,  &ppu10, &ppu11, &ppu12, &ppu13, &ppu14, &ppu15, &ppu16, &ppu17,
      &ppu18, &ppu19, &ppu20, &ppu21, NULL,   &ppu23, &ppu24, NULL,   &ppu26,
      &ppu27, &ppu28, &ppu29, &ppu30, &ppu31, NULL,   &ppu33, &ppu34, NULL,
      NULL,   &ppu37, &ppu38, &ppu39, &ppu40, &ppu41, &ppu42, &ppu43,
      // Disabled
      NULL,   &ppu1,  &ppu2,  &ppu3,  NULL,   NULL,   &ppu24, NULL,   &ppu24,
      NULL,   NULL,   &ppu24, NULL,   NULL,   &ppu24, &ppu15, NULL,   NULL,
      &ppu24, NULL,   NULL,   &ppu24, NULL,   NULL,   NULL,   NULL,   &ppu25,
      &ppu24, &ppu28, &ppu28, &ppu30, &ppu31, NULL,   &ppu32, &ppu35, NULL,
      NULL,   &ppu24, &ppu24, &ppu24, &ppu24, &ppu24, &ppu24, NULL,
  };

  const int num_dots = 341;
  const size_t num_shared_lines = ARRAY_SIZE(s_lines_shared);
  const size_t num_lines = s_ppu_num_lines[e->ci.system];
  e->ppu_steps = xmalloc(2 * num_lines * num_dots * sizeof(PPUStepFunc));
  if (!e->ppu_steps) return;
  for (int enabled = 0; enabled < 2; ++enabled) {
    int offset = enabled ? 0 : 44;
    for (size_t line = 0; line < num_lines; ++line) {
      const u8 line_type = line < num_shared_lines
                               ? s_lines_shared[line]
                               : s_system_lines[e->ci.system][line - num_shared_lines];
      for (int dot = 0; dot < num_dots; ++dot) {
        int step = (int)(line * num_dots + dot);
        e->ppu_steps[step * 2 + enabled] =
            s_funcs[s_steps[line_type][dot] + offset];
      }
    }
  }
}

static void ppu_sync(E* e, const char* reason) {
  P* p = &e->s.p;
  if (p->cy == e->s.cy) {
    DEBUG("ignoring ppu_sync(%s) cy=%"PRIu64"\n", reason, p->cy);
    return;
  }
  // Update p->cy immediately so ppu_sync() isn't called recursively.
  DEBUG("ppu_sync(\"%s\") %" PRIu64 " => %" PRIu64 "(delta=%" PRIu64
        ") state=%u\n",
        reason, p->cy, e->s.cy, e->s.cy - p->cy, p->state);
  u64 cy = p->cy;
  p->cy = e->s.cy;
  u64 next_ppu_cy = cy + e->ppu_divider - cy % e->ppu_divider;
  while (next_ppu_cy <= e->s.cy) {
    cy = next_ppu_cy;
    next_ppu_cy += e->ppu_divider;
    if (e->s.p.state >= 341u * s_ppu_num_lines[e->ci.system]) {
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE;
      return;
    }
    PPUStepFunc f = e->ppu_steps[e->s.p.state * 2 + e->s.p.enabled];
    e->s.p.enabled = e->s.p.next_enabled;
    DEBUG("(%" PRIu64 ") ppu_step: state=%u [%3u:%3u]\n", cy, e->s.p.state,
           ppu_dot(e), ppu_line(e));
    if (f) f(e, cy);
    e->s.p.state++;
  }
}

static inline bool y_in_range(P *p, u8 y) {
  return y <= 239 && (u8)(scany(p) - y) < ((p->ppuctrl & 0x20) ? 16 : 8);
}

static inline void shift_in(u64* word, u8 byte) {
  *word = (*word >> 8) | ((u64)byte << 56);
}

static inline u16 spr_chr_addr(u8 ppuctrl, u8 tile, u8 y) {
  return (ppuctrl & 0x20) ?
    // 8x16 sprites.
    ((tile & 1) << 12) | ((tile & 0xfe) << 4) | ((y & 8) << 1) | (y & 7) :
    // 8x8 sprites.
    ((ppuctrl & 8) << 9) | (tile << 4) | (y & 7);
}

static inline u8 spr_ptb(E* e, u8 tile, u8 addend, Ticks cy) {
  u8 result = chr_read(
      e, e->ppu_spr_map,
      spr_chr_addr(e->s.p.ppuctrl, tile, e->s.p.spr.y) + addend, cy, false);
  DEBUG("        [%" PRIu64 "] spr_ptb state=%u tile=%u [%u:%u]\n", cy,
        e->s.p.state, tile, ppu_dot(e), ppu_line(e));
  return result;
}

static void spr4(E* e, Ticks cy);
static void spr7(E* e, Ticks cy);

static void spr1(E *e, Ticks cy) { e->s.p.spr.t = e->s.p.oam[e->s.p.spr.s++]; }
static void spr2(E *e, Ticks cy) {
  if (!y_in_range(&e->s.p, e->s.p.spr.t)) {
    e->s.p.spr.s += 3;
    spr4(e, cy);
    return;
  }
  if (e->s.p.spr.s == 1) e->s.p.spr.spr0 = true;
  if (e->s.p.spr.d <= 32 - 3) { e->s.p.oam2[e->s.p.spr.d++] = e->s.p.spr.t; }
}
static void spr3(E *e, Ticks cy) { e->s.p.oam2[e->s.p.spr.d++] = e->s.p.oam[e->s.p.spr.s++]; }
static void spr4(E *e, Ticks cy) { e->s.p.spr.state = e->s.p.spr.s >= 256 ? 17 : e->s.p.spr.d >= 32 ? 9 : 1; }
static void spr5(E *e, Ticks cy) {
  if (!y_in_range(&e->s.p, e->s.p.spr.t)) {
    if (e->s.p.spr.s & 3) e->s.p.spr.s += 4;
    spr7(e, cy);
    return;
  }
  e->s.p.ppustatus |= 0x20;
}
static void spr6(E *e, Ticks cy) { ++e->s.p.spr.s; }
static void spr7(E *e, Ticks cy) { e->s.p.spr.state = e->s.p.spr.s >= 256 ? 17 : 9; }
static void spr8(E *e, Ticks cy) { e->s.p.spr.state = 17; }
static void spr9(E *e, Ticks cy) {
  if (!e->s.p.enabled) return;
  read_ntb(e, cy);  // garbage read
}
static void spr10(E *e, Ticks cy) {
  if (!e->s.p.enabled) return;
  read_atb(e, cy);  // garbage read
}
static void spr11(E *e, Ticks cy) {
  if (!e->s.p.enabled) return;
  P* p = &e->s.p;
  Spr* spr = &e->s.p.spr;
  spr->y = (scany(p) - 1) - p->oam2[spr->s];
  spr->tile = p->oam2[spr->s + 1];
  spr->at = p->oam2[spr->s + 2];
  if (spr->s + 4 <= spr->d) {
    if (spr->at & 0x80) {
      spr->y = ~spr->y;
    } // Flip Y.
    spr->ptbl = spr_ptb(e, spr->tile, 0, cy);
  } else {
    // Dummy read for MMC3 IRQ
    spr_ptb(e, 0xff, 0, cy);
  }
}
static void spr12(E *e, Ticks cy) {
  if (!e->s.p.enabled) return;
  P* p = &e->s.p;
  Spr* spr = &e->s.p.spr;
  int idx = spr->s >> 2;
  u8 x = p->oam2[spr->s + 3];

  if (spr->s + 4 <= spr->d) {
    u8 ptbh = spr_ptb(e, spr->tile, 8, cy);
    if (!(spr->at & 0x40)) {
      spr->ptbl = reverse(spr->ptbl);
      ptbh = reverse(ptbh);
    }
    u8 sprmask = !(p->ppumask & 4) && x < 8 ? 0xff << (8 - x) : 0xff;
    spr->shift.au8[idx] = spr->ptbl & sprmask;
    spr->shift.au8[idx + 8] = ptbh & sprmask;
    spr->pal.au8[idx] = ((spr->at & 3) + 4) << 2;
    shift_in(&spr->pri, (spr->at & 0x20) ? 0 : 0xff);
    shift_in(&spr->spr0mask, (spr->s == 0 && spr->spr0) ? 0xff : 0);
    spr->counter.au8[idx] = spr->counter.au8[idx + 8] = x;
    spr->next_any_active =
        p->state < 341 * (s_ppu_num_lines[e->ci.system] - 1) + 1;
  } else {
    // Dummy read for MMC3 IRQ
    spr_ptb(e, 0xff, 8, cy);
    // empty sprite.
    spr->shift.au8[idx] = spr->shift.au8[idx + 8] = 0;
    spr->pal.au8[idx] = 4 << 2;
    spr->pri >>= 8;
    spr->spr0mask >>= 8;
    spr->counter.au8[idx] = spr->counter.au8[idx + 8] = 0xff;
  }
  spr->s += 4;
}
static void spr13(E* e, Ticks cy) {
  e->s.p.spr.state = 18;
}

static void spr_step(E *e, Ticks cy) {
  static const PPUStepFunc steps[] = {
      NULL,
      // Sprite eval
      &spr1, &spr2, &spr3, NULL, &spr3, NULL, &spr3, &spr4,  // 65 .. 256
      // Sprite eval (d == 32)
      &spr1, &spr5, &spr6, NULL, &spr6, NULL, &spr6, &spr7,  // 65 .. 256
      // Sprite eval (s == 256)
      &spr8,  // 65 .. 256
      // Sprite fetch
      &spr9, NULL, &spr10, NULL, &spr11, NULL, &spr12, &spr13,  // 257 .. 320
  };
  PPUStepFunc f = steps[e->s.p.spr.state++];
  if (f) f(e, cy);
}

// APU stuff ///////////////////////////////////////////////////////////////////

static inline bool is_power_of_two(u32 x) {
  return x == 0 || (x & (x - 1)) == 0;
}

static inline void apu_update_chan(A *a, int chan) {
  a->update |= 1 << chan;
}

static void set_vol(A* a, int chan, u8 val) {
  if (val & 0x10) {
    a->vol.af32[chan] = (f32)(val & 0xf);
    apu_update_chan(a, chan);
  }
  a->envreload.au32[chan] = val & 0xf;
  a->cvol.au32[chan] = (val & 0x10) ? ~0 : 0;
  a->envloop.au32[chan] = (val & 0x20) ? ~0 : 0;
}

static void set_halt(A *a, int chan, u8 val) {
  // Halt is only delayed for a CPU cycle, so it's impossible to have two
  // delayed halts.
  a->halt = a->next_halt;
  a->next_halt.au16[chan] = (val & (chan == 2 ? 0x80 : 0x20)) ? ~0 : 0;
  a->write_halt_cy = a->cy;
}

static u16x8 get_sweep_target_or_mute(A* a) {
  u16x8 diff = V128_MAKE_U16(a->period.au16[0] >> a->swshift.au16[0],
                            a->period.au16[1] >> a->swshift.au16[1], 0, 0, 0, 0,
                            0, 0),
       ndiff = v128_add_u16(diff, V128_MAKE_U16(1, 0, 0, 0, 0, 0, 0, 0));
  u16x8 target = v128_blendv(
      v128_add_u16(a->period, diff),
      v128_and(v128_sub_u16(a->period, ndiff), v128_gt_u16(a->period, ndiff)),
      a->swneg);
  u16x8 mute = v128_or(v128_lt_u16(a->period, v128_bcast_u16(8)),
                      v128_gt_u16(target, v128_bcast_u16(0x7ff)));
  a->swmute_mask =
      v128_or(v128_not(mute), V128_MAKE_U16(0, 0, ~0, ~0, ~0, 0, 0, 0));
  return target;
}

static void set_sweep(A *a, int chan, u8 val) {
  a->swshift.au16[chan] = val & 7;
  a->swneg.au16[chan] = (val & 8) ? ~0 : 0;
  a->swperiod.au16[chan] = (val >> 4) & 7;
  a->swen.au16[chan] = (val & 0x80) ? ~0 : 0;
  a->swreload.au16[chan] = ~0;
  get_sweep_target_or_mute(a);
}

static bool is_len_enabled(A *a, int chan) {
  return a->reg[0x15] & (1 << chan);
}

static void set_len(A* a, int chan, u8 val) {
  static const u8 lens[] = {10, 254, 20,  2,  40, 4,  80, 6,  160, 8,  60,
                            10, 14,  12,  26, 14, 12, 16, 24, 18,  48, 20,
                            96, 22,  192, 24, 72, 26, 16, 28, 32,  30};
  a->len = a->next_len;
  a->next_len.au16[chan] = lens[val >> 3];
  a->write_len_cy = a->cy;
}

static void update_tri_play_mask(A* a) {
  a->play_mask.au16[2] = a->len.au16[2] && a->tricnt && a->period.au16[2] >= 2;
}

static void start_chan(A* a, int chan, u8 val) {
  if (is_len_enabled(a, chan)) {
    set_len(a, chan, val);
    if (chan == 2) {
      a->trireload = true;
      update_tri_play_mask(a);
    } else {
      a->start.au32[chan] = ~0;
      a->play_mask.au16[chan] = ~0;
    }
    if (chan < 2) {
      a->seq.au16[chan] = 0;
    }
    apu_update_chan(a, chan);
  }
}

static void start_dmc(A* a) {
  a->dmcaddr = 0xc000 + (a->reg[0x12] << 6);
  a->dmcbytes = a->reg[0x13] << 4;
  a->dmcen = true;
}

static void set_period(A* a, int chan, u16 val) {
  a->period.au16[chan] = val;
  if (chan < 2) {
    get_sweep_target_or_mute(a);
  } else if (chan == 2) {
    update_tri_play_mask(a);
  }
}

static void set_period_lo(A* a, int chan, u8 val) {
  set_period(a, chan, (a->period.au16[chan] & 0x700) | val);
}

static void set_period_hi(A* a, int chan, u8 val) {
  set_period(a, chan, ((val & 7) << 8) | (a->period.au16[chan] & 0xff));
  start_chan(a, chan, val);
}

static void sched_next_dmc_fetch(E* e, Ticks cy, const char* reason) {
  A* a = &e->s.a;
  sched_at(
      e, SCHED_DMC_FETCH,
      cy +
          ((a->period.au16[4] + 1) * (7 - a->seq.au16[4]) + a->timer.au16[4]) *
              e->apu_divider +
          (!(a->state & 1) + 1) * e->cpu_divider,
      reason);
}

static void apu_tick(E *e, u64 cy, bool odd) {
  static const u8 pduty[][8] = {{0, 1, 0, 0, 0, 0, 0, 0},
                                {0, 1, 1, 0, 0, 0, 0, 0},
                                {0, 0, 0, 0, 1, 1, 1, 1},
                                {1, 0, 0, 1, 1, 1, 1, 1}};
  static const u8 trisamp[] = {15, 14, 13, 12, 11, 10, 9,  8,  7,  6, 5,
                               4,  3,  2,  1,  0,  0,  1,  2,  3,  4, 5,
                               6,  7,  8,  9,  10, 11, 12, 13, 14, 15};

  A* a = &e->s.a;
  AudioBuffer* ab = &e->audio_buffer;
  u16x8 timer_diff = odd ? V128_MAKE_U16(1, 1, 1, 1, 1, 0, 0, 0)
                         : V128_MAKE_U16(0, 0, 1, 0, 0, 0, 0, 0);
  u16x8 timer0 = v128_lt_u16(a->timer, timer_diff);
  a->timer = v128_blendv(v128_sub_u16(a->timer, timer_diff), a->period, timer0);
  timer0 = v128_and(timer0, a->play_mask);

  f32x4 sample = a->sample;
  if (timer0.au16[0] | timer0.au16[1] | timer0.au16[2] | timer0.au16[3] |
      timer0.au16[4]) {
    // Advance the sequence for reloaded timers.
    a->seq = v128_and(v128_add_u16(a->seq, v128_and(v128_bcast_u16(1), timer0)),
                      V128_MAKE_U16(7, 7, 31, 0, 7, 0, 0, 0));

    if (timer0.au16[0]) {
      sample.af32[0] = pduty[a->reg[0] >> 6][a->seq.au16[0]];
      apu_update_chan(a, 0);
    }
    if (timer0.au16[1]) {
      sample.af32[1] = pduty[a->reg[4] >> 6][a->seq.au16[1]];
      apu_update_chan(a, 1);
    }
    if (timer0.au16[2]) {
      sample.af32[2] = trisamp[a->seq.au16[2]];
      apu_update_chan(a, 2);
    }
    if (timer0.au16[3]) {
      a->noise =
          (a->noise >> 1) |
          (((a->noise << 14) ^ (a->noise << ((a->reg[0xe] & 0x80) ? 8 : 13))) &
           0x4000);
      sample.af32[3] = (f32)(a->noise & 1);
      apu_update_chan(a, 3);
    }
    if (timer0.au16[4]) {
      if (a->dmcbufstate) {
        DEBUG("   dmc timer overflow (cy: %" PRIu64 ") (seq=%u) (timer=>%u)\n",
              cy, a->seq.au16[4], a->timer.au16[4]);
        u8 newdmcout = a->dmcout + ((a->dmcshift & 1) << 2) - 2;
        if (newdmcout <= 127) {
          a->dmcout = newdmcout;
          apu_update_chan(a, 4);
        }
        a->dmcshift >>= 1;
      }
      if (a->seq.au16[4] == 0) {
        if (a->dmcen) {
          DEBUG("  dmc output finished, fetch (cy: %" PRIu64 ")\n", cy);
          a->dmcfetch = true;
        }
        if (a->dmcbufstate) {
          DEBUG("  copy buf -> sr (cy: %" PRIu64 ") (bufstate=%u=>%u)\n", cy,
                a->dmcbufstate, a->dmcbufstate - 1);
          a->dmcshift = a->dmcbuf;
          --a->dmcbufstate;
        }
      }
    }
    a->sample = sample;
  }

  if (odd && a->dmcfetch) {
    sched_occurred(e, SCHED_DMC_FETCH, cy);
    sched_next_dmc_fetch(e, cy + e->cpu_divider, "dmc fetch occurred");
    u16 step = e->s.c.step - 1;
    if (step < STEP_DMC) {
      e->s.c.dmc_step = step; // TODO: Should finish writes first?
      u8 stall = s_dmc_stall[s_opcode_bits[step]];
      e->s.c.step = STEP_DMC + (4 - stall);
      e->s.c.bits = s_opcode_bits[e->s.c.step++];
      DEBUG(" QUEUE dmcfetch (cy: %" PRIu64 " (stall %d, step %d, seq %d):\n",
            cy, stall, step, a->seq.au16[4]);
    } else {
      DEBUG(" dmcfetch skipped (cy: %" PRIu64 "):\n", cy);
    }
    a->dmcfetch = false;
  }

  u8 update = a->update;
  if (a->update) {
    u16x8 play_mask = v128_and(a->play_mask, a->swmute_mask);
    u32x4 play_mask4 =
        v128_or(v128_sext_s16_s32(play_mask), V128_MAKE_S32(0, 0, -1, 0));
    f32x4 sampvol = v128_mul_f32(v128_and(sample, play_mask4), a->vol);

    if (a->update & 0b11) {
      static const f32 PA = 0.00179243811624196780f,
                       PB = 0.01113128890176917629f,
                       PC = -0.00008652593542076564f;
      f32 p = sampvol.af32[0] + sampvol.af32[1];
      a->pulse_mixed = PA + p * (PB + p * PC);
    }
    if (a->update & 0b11100) {
      static const f32 TA = 0.00301475811951945616f,
                       TB = 0.00672613157755397317f,
                       TC = -0.00002214573369713896f,
                       TD = 0.00000003625915434472f,
                       tri_factor = 2.7516713261213077f,
                       noise_factor = 1.8493587125234867f;
      f32 t = tri_factor * sampvol.af32[2] + noise_factor * sampvol.af32[3] +
              a->dmcout;
      a->tridmc_mixed = TA + t * (TB + t * (TC + t * TD));
    }
    a->base_mixed = a->mixed = a->pulse_mixed + a->tridmc_mixed;
    a->update = 0;
  }

  if (e->mapper_apu_tick) {
    e->mapper_apu_tick(e, update, odd);
  }

  // Store twice so we don't have to wrap when filtering.
  const size_t absize = 128; // Wrap after using half of the buffer.
  ab->buffer[ab->bufferi] = ab->buffer[ab->bufferi + absize] = a->mixed;
  ab->bufferi = (ab->bufferi + 1) & (absize - 1);

  ab->freq_counter += ab->frequency;
  if (VALUE_WRAPPED(ab->freq_counter, e->cpu_ticks_per_second)) {
    // 128-tap low-pass filter @ 894.8kHz: pass=12kHz, stop=20kHz
#define LPF_DATA                                                              \
  0.00913f, -0.00143f, -0.00141f, -0.00144f, -0.00151f, -0.00162f, -0.00177f, \
      -0.00194f, -0.00213f, -0.00234f, -0.00256f, -0.00277f, -0.00300f,       \
      -0.00321f, -0.00342f, -0.00360f, -0.00377f, -0.00390f, -0.00400f,       \
      -0.00408f, -0.00410f, -0.00407f, -0.00399f, -0.00387f, -0.00368f,       \
      -0.00343f, -0.00310f, -0.00271f, -0.00225f, -0.00171f, -0.00110f,       \
      -0.00042f, 0.00033f, 0.00116f, 0.00205f, 0.00302f, 0.00405f, 0.00514f,  \
      0.00629f, 0.00748f, 0.00872f, 0.01000f, 0.01131f, 0.01264f, 0.01398f,   \
      0.01534f, 0.01669f, 0.01803f, 0.01935f, 0.02064f, 0.02189f, 0.02310f,   \
      0.02426f, 0.02535f, 0.02637f, 0.02731f, 0.02816f, 0.02892f, 0.02959f,   \
      0.03015f, 0.03061f, 0.03095f, 0.03118f, 0.03130f, 0.03130f, 0.03118f,   \
      0.03095f, 0.03061f, 0.03015f, 0.02959f, 0.02892f, 0.02816f, 0.02731f,   \
      0.02637f, 0.02535f, 0.02426f, 0.02310f, 0.02189f, 0.02064f, 0.01935f,   \
      0.01803f, 0.01669f, 0.01534f, 0.01398f, 0.01264f, 0.01131f, 0.01000f,   \
      0.00872f, 0.00748f, 0.00629f, 0.00514f, 0.00405f, 0.00302f, 0.00205f,   \
      0.00116f, 0.00033f, -0.00042f, -0.00110f, -0.00171f, -0.00225f,         \
      -0.00271f, -0.00310f, -0.00343f, -0.00368f, -0.00387f, -0.00399f,       \
      -0.00407f, -0.00410f, -0.00408f, -0.00400f, -0.00390f, -0.00377f,       \
      -0.00360f, -0.00342f, -0.00321f, -0.00300f, -0.00277f, -0.00256f,       \
      -0.00234f, -0.00213f, -0.00194f, -0.00177f, -0.00162f, -0.00151f,       \
      -0.00144f, -0.00141f, -0.00143f, 0.00913f
    static const alignas(16) f32 h[4][128 + 4] = {
        {LPF_DATA, 0, 0, 0, 0},
        {0, LPF_DATA, 0, 0, 0},
        {0, 0, LPF_DATA, 0, 0},
        {0, 0, 0, LPF_DATA, 0},
    };
    static const alignas(16) u32x4 mask[4] = {
        {.au32 = { ~0, ~0, ~0, ~0 }},
        {.au32 = {  0, ~0, ~0, ~0 }},
        {.au32 = {  0,  0, ~0, ~0 }},
        {.au32 = {  0,  0,  0, ~0 }},
    };

    assert(absize == ARRAY_SIZE(h[0]) - 4);

    // Resample to destination frequency, with low-pass filter.
    f32x4 accum4 = {0};
    u32 unalign = ab->bufferi & 3;
    const f32x4* h4 = (const f32x4*)&h[unalign][0];
    f32x4* buf4 = (f32x4*)&ab->buffer[ab->bufferi & ~3];
    u32x4 mask4 = mask[unalign];
    accum4 = v128_mul_f32(*h4++, v128_and(*buf4++, mask4));
    for (size_t i = 0; i < absize / 4 - 1; ++i) {
      // filter is symmetric, so can be indexed in same direction.
      accum4 = v128_add_f32(accum4, v128_mul_f32(*h4++, *buf4++));
    }
    accum4 = v128_add_f32(
        accum4, v128_mul_f32(*h4++, v128_and(*buf4++, v128_not(mask4))));
    if (ab->position >= ab->end) {
      e->s.event |= EMULATOR_EVENT_INVALID_OPCODE;
      return;
    }
    *ab->position++ =
        accum4.af32[0] + accum4.af32[1] + accum4.af32[2] + accum4.af32[3];
  }
}

static void apu_quarter(A *a) {
  // pulse 1, pulse 2, noise envelope
  const f32x4 ffff = v128_bcast_f32(15), oldvol = a->vol;
  u32x4 env0 = v128_eqz_u32(a->envdiv),
                 env0_start = v128_or(env0, a->start),
                 decay0 = v128_eqz_u32(a->decay);
  a->decay = v128_or(
      v128_and(a->decay, v128_not(env0_start)),
      v128_or(v128_and(v128_sub_f32(a->decay, v128_bcast_f32(1)),
                       v128_and(v128_and(v128_not(a->start), env0),
                                v128_not(decay0))),
              v128_and(ffff, v128_or(a->start, v128_and(v128_and(env0, decay0),
                                                        a->envloop)))));
  a->envdiv = v128_blendv(v128_sub_u32(a->envdiv, v128_bcast_u32(1)),
                          a->envreload, env0_start);
  a->vol = v128_blendv(a->decay, a->vol, a->cvol);
  u32x4 volchanged = v128_ne_f32(a->vol, oldvol);
  for (int i = 0; i < 4; ++i) {
    if (volchanged.au32[i]) {
      assert(i != 2);
      apu_update_chan(a, i);
    }
  }
  a->start = V128_MAKE_U32(0, 0, 0, 0);

  // triangle linear counter
  // If the linear counter reload flag is set,
  if (a->trireload) {
    // ... the linear counter is reloaded with the counter reload value.
    a->tricnt = a->reg[8] & 0x7f;
    update_tri_play_mask(a);
    apu_update_chan(a, 2);
  } else if (a->tricnt) {
    // ... otherwise if the linear counter is non-zero, it is decremented.
    --a->tricnt;
  }
  if (a->play_mask.au16[2] && a->tricnt == 0) {
    update_tri_play_mask(a);
    apu_update_chan(a, 2);
  }
  // If the control flag is clear, the linear counter reload flag is cleared.
  if (!(a->reg[8] & 0x80)) {
    a->trireload = 0;
  }
}

static void apu_half(E *e, Ticks cy) {
  A* a = &e->s.a;
  // length counter
  if (cy - a->write_halt_cy > e->cpu_divider) {
    a->halt = a->next_halt;
  }
  u16x8 len0;
  if (cy - e->cpu_divider == a->write_len_cy) {
    LOG("    [%"PRIu64"]: update_len diff == cpu_divider\n", cy);
    len0 = v128_eqz_u16(a->len);
    a->len = v128_blendv(a->len, a->next_len, v128_eqz_u16(a->len));
  } else {
    a->len = a->next_len;
    len0 = v128_eqz_u16(a->len);
  }
  a->len = v128_sub_u16(
      a->len, v128_and(v128_bcast_u16(1), v128_not(v128_or(len0, a->halt))));
  a->next_len = a->len;
  a->play_mask = v128_and(a->play_mask, v128_not(len0));

  // sweep unit
  u16x8 target = get_sweep_target_or_mute(a);
  u16x8 swdiv0 = v128_eqz_u16(a->swdiv), swshift0 = v128_eqz_u16(a->swshift),
        swupdate =
            v128_and(v128_and(v128_and(v128_not(swshift0), swdiv0), a->swen),
                     a->swmute_mask),
        swdec = v128_not(v128_or(swdiv0, a->swreload));
  a->period = v128_blendv(a->period, target, swupdate);
  a->swdiv = v128_blendv(a->swperiod, v128_sub_u16(a->swdiv, v128_bcast_u16(1)),
                         swdec);
  a->swreload = v128_zero();
  get_sweep_target_or_mute(a);
}

static void apu_sync(E* e) {
  A* a = &e->s.a;
  if (a->cy == e->s.cy) {
    DEBUG("ignoring apu_sync cy=%" PRIu64 "\n", a->cy);
    return;
  }
#if 0
  printf("> apu sync %" PRIu64 " -> %" PRIu64 " (%" PRId64 ")\n", a->cy,
         e->s.cy, e->s.cy - a->cy);
#endif
  u64 cy = a->cy;
  u64 cpu_divider = e->cpu_divider;
  u64 apu_divider = e->apu_divider;
  u64 next_apu_cy = cy + e->cpu_divider - cy % e->cpu_divider;
#if 0
  printf("apu_sync() cy=%" PRIu64 " e->s.cy=%" PRIu64 " (FRAME_IRQ=%" PRIu64
         " DMC_FETCH=%" PRIu64 ")\n",
         cy, e->s.cy, e->s.sc.when[SCHED_FRAME_IRQ],
         e->s.sc.when[SCHED_DMC_FETCH]);
#endif
  switch (e->ci.system) {
    case SYSTEM_NTSC:
    case SYSTEM_DENDY:
      while (next_apu_cy <= e->s.cy) {
        cy += cpu_divider;
        next_apu_cy += e->cpu_divider;
        apu_tick(e, cy, a->state & 1);
        switch (a->state++) {
          case 3: if (a->reg[0x17] & 0x80) { apu_quarter(a); apu_half(e, cy); } break;
          case 7460: apu_quarter(a); break;
          case 14916: apu_quarter(a); apu_half(e, cy); break;
          case 22374:
            apu_quarter(a);
            if (!(a->reg[0x17] & 0x80)) { a->state += 3726 * 2; }
            break;
          case 37283:
          irq_ntsc:
            if (!(a->reg[0x17] & 0xc0)) {
              DEBUG("     [%" PRIu64 "] frame irq\n", cy);
              e->s.c.irq |= IRQ_FRAME;
              sched_occurred(e, SCHED_FRAME_IRQ, cy);
              sched_at(e, SCHED_FRAME_IRQ,
                       cy + (a->state == 4 ? 14914 * apu_divider : cpu_divider),
                       "frame irq occurred");
            }
            break;
          case 37284: apu_quarter(a); apu_half(e, cy); goto irq_ntsc;
          case 37285: a->state = 4; goto irq_ntsc;
        }
      }
      break;
    case SYSTEM_PAL:
      while (next_apu_cy <= e->s.cy) {
        cy += cpu_divider;
        next_apu_cy += e->cpu_divider;
        apu_tick(e, cy, a->state & 1);
        switch (a->state++) {
          case 3: if (a->reg[0x17] & 0x80) { apu_quarter(a); apu_half(e, cy); } break;
          case 8313: apu_quarter(a); break;
          case 16630: apu_quarter(a); apu_half(e, cy); break;
          case 24942:
            apu_quarter(a);
            if (!(a->reg[0x17] & 0x80)) { a->state += 4156 * 2; }
            break;
          case 41567:
          irq_pal:
            if (!(a->reg[0x17] & 0xc0)) {
              static u64 last_irq_cy = 0;
              DEBUG("     [%" PRIu64 "] frame irq (%" PRIu64 ")\n", cy,
                    cy - last_irq_cy);
              last_irq_cy = cy;
              (void)last_irq_cy;
              e->s.c.irq |= IRQ_FRAME;
              sched_occurred(e, SCHED_FRAME_IRQ, cy);
              sched_at(e, SCHED_FRAME_IRQ,
                       cy + (a->state == 4 ? 16626 * apu_divider : cpu_divider),
                       "frame irq occurred");
            }
            break;
          case 41568: apu_quarter(a); apu_half(e, cy); goto irq_pal;
          case 41569: a->state = 4; goto irq_pal;
        }
      }
      break;
  }
  a->cy = cy;
}

// CPU stuff ///////////////////////////////////////////////////////////////////

static void print_byte(u16 addr, u8 val, int channel, const char chrs[8]) {
#if LOGLEVEL >= 2
  static const char chan_str[][6] = {"1    ", " 2   ", "  T  ",
                                     "   N ", "    D", "xxxxx",
                                     "V    ", " V   ", "  S  "};
  u8 cval[256] = {0};
  char new_chrs[9] = {0};
  for (int i = 0; i < 8; ++i) {
    bool set = !!(val & (0x80 >> i));
    new_chrs[i] = set ? chrs[i] : (chrs[i] | 32);
    cval[(int)chrs[i]] = (cval[(int)chrs[i]] << 1) | set;
  }
  LOG("  write(%04hx, %02hhx) %s (%s)", addr, val, chan_str[channel], new_chrs);
  int seen[256] = {0};
  for (int i = 0; i < 8; ++i) {
    if (!seen[(int)chrs[i]]) {
      LOG(" %c=%d", chrs[i], cval[(int)chrs[i]]);
      seen[(int)chrs[i]] = 1;
    }
  }
  LOG("\n");
#endif
}

static inline void inc_ppu_addr(E* e) {
  P* p = &e->s.p;
  if (p->enabled && p->state < 341 * 241 + 1) {
    incv(p);
    inch(p);
  } else {
    p->v = (p->v + ((p->ppuctrl & 4) ? 32 : 1)) & 0x3fff;
  }
}

static inline u8 read_joyp(E* e, int index, bool write, u8 val) {
  J* j = &e->s.j;
  if (e->joypad_info.callback) {
    bool strobe = write && (val & 1) == 1;
    e->s.c.read_input = true;
    SystemInput sys;
    ZERO_MEMORY(sys);
    e->joypad_info.callback(&sys, e->joypad_info.user_data, strobe);
    for (int i = 0; i < 2; ++i) {
      ControllerInput* ctrl = &sys.port[i];
      j->port[i].type = ctrl->type;
      switch (ctrl->type) {
        case CONTROLLER_JOYPAD:
          // The high-to-low transition latches both pads. A second low
          // write (e.g. changing OUT1/OUT2) must preserve the serial position.
          if (strobe || j->S) {
            j->port[i].serial =
                0xffffff00 | (ctrl->joyp.right << 7) | (ctrl->joyp.left << 6) |
                (ctrl->joyp.down << 5) | (ctrl->joyp.up << 4) |
                (ctrl->joyp.start << 3) | (ctrl->joyp.select << 2) |
                (ctrl->joyp.B << 1) | (ctrl->joyp.A << 0);
            j->port[i].orig_serial = j->port[i].serial;
            if (j->port[i].serial) {
              print_byte(0x4016 + i, j->port[i].serial, 5, "RLDUTEBA");
            }
          }
          break;
        case CONTROLLER_ZAPPER:
          j->port[i].zapfbidx = ctrl->zap.y * SCREEN_WIDTH + ctrl->zap.x;
          j->port[i].trigger = ctrl->zap.trigger;
          if (ctrl->zap.trigger) {
            j->port[i].triggercy = e->s.cy;
          }
          break;
        case CONTROLLER_SNES_MOUSE:
          if (write || j->S) {
            s8 dx = ctrl->mouse.dx, dy = ctrl->mouse.dy;
            u8 b1 = (ctrl->mouse.rmb << 7) | (ctrl->mouse.lmb << 6) |
                    ((j->port[i].sensitivity & 3) << 4) | 1;
            // 2's complement to sign-magnitude
            u8 b2 = dy < 0 ? 0x80 | (u8)(-dy) : dy;
            u8 b3 = dx < 0 ? 0x80 | (u8)(-dx) : dx;
            j->port[i].serial =
                ((u32)reverse(b3) << 24) | (reverse(b2) << 16) | (reverse(b1) << 8);
            j->port[i].orig_serial = j->port[i].serial;
          }
          break;
      }
    }
  } else {
    for (int i = 0; i < 2; ++i) {
      j->port[i].type = CONTROLLER_JOYPAD;
      j->port[i].serial = j->port[i].orig_serial = 0;
    }
  }

  if (write) {
    e->s.j.S = val & 1;
  } else {
    switch(j->port[index].type) {
      case CONTROLLER_JOYPAD:
      case CONTROLLER_SNES_MOUSE: {
        u8 result = (e->s.c.open_bus & ~0x1f) | (j->port[index].serial & 1);
        j->port[index].serial = (j->port[index].serial >> 1) | 0x80000000;
        return result;
      }
      case CONTROLLER_ZAPPER: {
        const Ticks s_trigger_cy = e->master_ticks_per_second / 10;  // ~100ms
        static const int s_scanlines[] = {0, 19, 24, 26};
        bool trigger = e->s.cy - j->port[index].triggercy < s_trigger_cy;
        u32 fbidx = j->port[index].zapfbidx;
        int dlines = MAX(0, (int)((e->s.p.fbidx - fbidx) / 256));
        int color = e->frame_buffer[fbidx];
        int brightness = (color & 15) >= 14 ? 0 : (color >> 4) & 3;
        bool light = fbidx < SCREEN_WIDTH * SCREEN_HEIGHT &&
                     dlines < s_scanlines[brightness];
        return (e->s.c.open_bus & ~0x18) | (trigger << 4) | (!light << 3);
      }
    }
  }
  return e->s.c.open_bus;
}

static inline u16 get_u16(u8 hi, u8 lo) { return (hi << 8) | lo; }

static void oam_write(E* e, u8 addr, u8 val) {
  e->s.p.oam[addr] = (addr & 3) == 2 ? val & 0xe3 : val;
}

static inline u8 rom_read(E *e, u16 addr) {
  u8 value = e->prg_rom_map[(addr >> 13) & 3][addr & 0x1fff];
  if (e->rom_filter) value = e->rom_filter(e->rom_filter_user, addr, value);
  return e->s.c.open_bus = value;
}

static u8 cpu_read(E *e, u16 addr) {
  C* c = &e->s.c;
  if (LIKELY(addr >= 0x8000)) {
    // Some mappers (just mmc5?) snoop on access to the vectors.
    if (UNLIKELY(addr >= 0xfffa)) {
      return c->open_bus = e->mapper_read(e, addr);
    }
    return rom_read(e, addr);
  }

  A* a = &e->s.a;
  switch (addr >> 12) {
  case 0: case 1: // Internal RAM
    return c->open_bus = c->ram[addr & 0x7ff];

  case 2: case 3: { // PPU
    P *p = &e->s.p;
    switch (addr & 7) {
      case 0: case 1: case 3: case 5: case 6:
        return c->open_bus = p->ppulast;

      case 2: {
        ppu_sync(e, "$2002 read");
        if (e->s.c.cy - p->nmi_cy < e->ppu_divider) {
          p->ppustatus &= ~0x80;
        }
        u8 result = (p->ppustatus & 0xe0) | (p->ppulast & 0x1f);
        p->ppustatus &= ~0x80;  // Clear NMI flag.
        p->w = 0;
        if (e->s.c.cy - p->nmi_cy < 3 * e->ppu_divider) {
          e->s.c.req_nmi = false;
        }
#if 0
        if (e->s.c.opcode == 0xac || e->s.c.opcode == 0xae) {
          printf("     [%" PRIu64 "] ppu:status=%02hhx [%3u:%3u] (%+" PRId64
                 ")\n",
                 e->s.c.cy, result, ppu_dot(e), ppu_line(e),
                 e->s.c.cy - p->nmi_cy);
        }
#endif
        return c->open_bus = result;
      }
      case 4:
        ppu_sync(e, "$2004 read");
        return c->open_bus = p->oam[p->oamaddr];
      case 7: {
        ppu_sync(e, "$2007 read");
        u8 result = p->ppulast = ppu_read(e, p->v);
        inc_ppu_addr(e);
        if (e->mapper_on_ppu_addr_updated)
          e->mapper_on_ppu_addr_updated(e, p->v, e->s.c.cy, true);
        return c->open_bus = result;
      }
    }
  }

  case 4: // APU & I/O
    switch (addr - 0x4000) {
      case 0x15: {
        apu_sync(e);
        u8 result = ((c->irq & (IRQ_FRAME | IRQ_DMC | IRQ_MAPPER)) << 6) |
                    (c->open_bus & 0x20) | (a->dmcen << 4) |
                    ((a->next_len.au16[3] > 0) << 3) | ((a->next_len.au16[2] > 0) << 2) |
                    ((a->next_len.au16[1] > 0) << 1) | (a->next_len.au16[0] > 0);
        c->irq &= ~IRQ_FRAME; // ACK frame interrupt.
        DEBUG("Read $4015 => %0x (@cy: %" PRIu64 ")\n", result, e->s.cy);
        return result;
      }
      case 0x16: return c->open_bus = read_joyp(e, 0, false, 0);  // JOY1
      case 0x17: return c->open_bus = read_joyp(e, 1, false, 0);  // JOY2
    }
    // fallthrough
  case 5:
    break;

  case 6: case 7:
    return c->open_bus = e->mapper_prg_ram_read(e, addr);

   // ROM
  default:
    UNREACHABLE();
  }
  return c->open_bus = e->mapper_read(e, addr);
}

static void cpu_write(E *e, u16 addr, u8 val) {
  P* p = &e->s.p;
  C* c = &e->s.c;
  DEBUG("     write(%04hx, %02hhx)\n", addr, val);
  switch (addr >> 12) {
  case 0: case 1: // Internal RAM
    c->ram[addr & 0x7ff] = val;
    break;

  case 2: case 3: { // PPU
    ppu_sync(e, "$2xxx write");
    p->ppulast = val;
    switch (addr & 0x7) {
    case 0:
      if ((p->ppuctrl ^ val) & 0x80) {
        DEBUG("[%" PRIu64 "] $2000 = %02x -> %02x (state=%u)\n", e->s.cy,
              p->ppuctrl, val, e->s.p.state);
        if (p->ppustatus & val & 0x80) {
            c->req_nmi = true;
            DEBUG("     [%" PRIu64 "] NMI from write\n", e->s.cy);
        }
        if (val & 0x80) {
          sched_next_nmi(e, e->s.c.cy, true, "$2000 write");
        } else {
          sched_clear(e, SCHED_NMI);
          if (e->s.c.cy - p->nmi_cy < 3 * e->ppu_divider) {
            DEBUG("     [%" PRIu64 "] canceling NMI from write\n", e->s.cy);
            c->req_nmi = false;
          }
        }
      }
      // TODO: figure out proper state here for PAL+Dendy
      if (p->state == 89003) {
        printf("     [%" PRIu64 "] canceling NMI from write w/ clear\n",
               e->s.cy);
        c->req_nmi = false;
      }
      p->ppuctrl = val;
      // t: ...BA.. ........ = d: ......BA
      p->t = (p->t & 0xf3ff) | ((val & 3) << 10);
      if (e->mapper_reschedule_irq)
        e->mapper_reschedule_irq(e, e->s.p.state, e->s.c.cy);
      DEBUG("(%" PRIu64 ") [%3u:%3u]: ppu:t=%04hx  (ctrl=%02x)\n", e->s.cy,
            ppu_dot(e), ppu_line(e), p->t, val);
      goto io;
    case 1:
      if ((val ^ p->ppumask) & 0x18) {
        DEBUG("[%" PRIu64 "] $2001 = %02x -> %02x (state=%u)\n", e->s.cy,
              p->ppumask, val, e->s.p.state);
        if (p->state > 89340) {
          p->toggled_rendering_near_skipped_cycle = true;
        }
        // HACK: mmc5 detects when rendering is disabled.
        if (e->ci.mapper == 5 && (val & 0x18) == 0) {
          e->s.m.mmc5.in_frame = false;
          e->s.m.mmc5.lastaddr = ~0;
        }
      }
      p->ppumask = val;
      if (p->ppuctrl & 0x80) {
        sched_next_nmi(e, e->s.c.cy, true, "$2001 write");
      }
      sched_next_frame(e, e->s.c.cy, true, "$2001 write");
      if (e->mapper_reschedule_irq)
        e->mapper_reschedule_irq(e, e->s.p.state, e->s.c.cy);
      p->bgmask = (p->ppumask & 8) ? 0xf : 0;
      p->next_enabled = !!(val & 0x18);
      p->emphasis = (val << 1) & 0x1c0;
      update_palette(e);
      goto io;
    case 3: p->oamaddr = val; goto io;
    case 4:
      // TODO: handle writes during rendering.
      oam_write(e, p->oamaddr++, val);
      goto io;
    case 5:
      if ((p->w ^= 1)) {
        // w was 0.
        // t: ....... ...HGFED = d: HGFED...
        // x:              CBA = d: .....CBA
        p->x = val & 7;
        p->t = (p->t & 0xffe0) | (val >> 3);
        DEBUG("(%" PRIu64 ") [%3u:%3u]: $2005<=%u  ppu:t=%04hx x=%02hhx w=0\n",
              e->s.cy, ppu_dot(e), ppu_line(e), val, p->t, p->x);
      } else {
        // w was 1.
        // t: CBA..HG FED..... = d: HGFEDCBA
        p->t = (p->t & 0x8c1f) | ((val & 7) << 12) | ((val & 0xf8) << 2);
        DEBUG("(%" PRIu64 ") [%3u:%3u]: $2005<=%u  ppu:t=%04hx w=1\n", e->s.cy,
              ppu_dot(e), ppu_line(e), val, p->t);
      }
      goto io;
    case 6:
      if ((p->w ^= 1)) {
        // w was 0.
        // t: .FEDCBA ........ = d: ..FEDCBA
        // t: X...... ........ = 0
        p->t = (p->t & 0xff) | ((val & 0x3f) << 8);
        DEBUG("(%" PRIu64 ") [%3u:%3u]: $2006<=%u ppu:t=%04hx w=0\n", e->s.cy,
              ppu_dot(e), ppu_line(e), val, p->t);
      } else {
        // w was 1.
        // t: ....... HGFEDCBA = d: HGFEDCBA
        // v                   = t
        p->v = p->t = (p->t & 0xff00) | val;
        if (e->mapper_on_ppu_addr_updated)
          e->mapper_on_ppu_addr_updated(e, p->v, e->s.cy, true);
        DEBUG("(%" PRIu64 ") [%3u:%3u]: $2006<=%u ppu:v=%04hx t=%04hx w=1\n",
              e->s.cy, ppu_dot(e), ppu_line(e), val, p->v, p->t);
      }
      goto io;
    case 7: {
      u16 oldv = p->v;
      ppu_write(e, p->v, val);
      inc_ppu_addr(e);
      if (e->mapper_on_ppu_addr_updated)
        e->mapper_on_ppu_addr_updated(e, p->v, e->s.cy, true);
      DEBUG("  (%" PRIu64 ") [%3u:%3u]: ppu:write(%04hx)=%02hhx, v=%04hx\n",
            e->s.cy, ppu_dot(e), ppu_line(e), oldv, val, p->v);
      goto io;
    }
    }
    break;
  }

  case 4: { // APU & I/O
    static const u16 s_noiserate[] = {1,   3,   7,   15,  31,  47,  63,   79,
                                      100, 126, 189, 253, 380, 507, 1016, 2033};
    static const u16 dmcrate[] = {213, 189, 169, 159, 142, 126, 112, 106,
                                  94,  79,  70,  63,  52,  41,  35,  26};
    apu_sync(e);
    A* a = &e->s.a;
    switch (addr - 0x4000) {
      // Pulse1
      case 0x00: set_vol(a, 0, val); set_halt(a, 0, val); goto apu;
      case 0x01: set_sweep(a, 0, val); goto apu;
      case 0x02: set_period_lo(a, 0, val); goto apu;
      case 0x03: set_period_hi(a, 0, val); goto apu;

      // Pulse2
      case 0x04: set_vol(a, 1, val); set_halt(a, 1, val); goto apu;
      case 0x05: set_sweep(a, 1, val); goto apu;
      case 0x06: set_period_lo(a, 1, val); goto apu;
      case 0x07: set_period_hi(a, 1, val); goto apu;

      // Triangle
      case 0x08: set_halt(a, 2, val); goto apu;
      case 0x0a: set_period_lo(a, 2, val); goto apu;
      case 0x0b: set_period_hi(a, 2, val); goto apu;

      // Noise
      case 0x0c: set_vol(a, 3, val); set_halt(a, 3, val); goto apu;
      case 0x0e: set_period(a, 3, s_noiserate[val & 15]); goto apu;
      case 0x0f: start_chan(a, 3, val); goto apu;

      // DMC
      case 0x10:
        a->period.au16[4] = dmcrate[val & 15];
        if (a->dmcen) {
          sched_next_dmc_fetch(e, e->s.c.cy, "$4010 write");
        } else {
          sched_clear(e, SCHED_DMC_FETCH);
        }
        if (!(val & 0x80)) { c->irq &= ~IRQ_DMC; }
        goto apu;
      case 0x11:
        a->dmcout = val & 0x7f;
        apu_update_chan(a, 4);
        goto apu;
      case 0x12: case 0x13: goto apu;

      case 0x15:
        if (val & 0x10) {
          if (!a->dmcen) {
            if (!a->dmcbufstate) {
              DEBUG("STARTing DMC with fetch (cy: %" PRIu64
                    ") (bufstate=%u) (seq=%u)\n",
                    e->s.cy, a->dmcbufstate, a->seq.au16[4]);
              a->dmcfetch = true;
              sched_at(e, SCHED_DMC_FETCH,
                       e->s.c.cy + (!(a->state & 1) + 1) * e->cpu_divider,
                       "$4015 write !dmcbufstate");
            } else {
              DEBUG("STARTing DMC WITHOUT fetch (cy: %" PRIu64 ") (seq=%u)\n",
                    e->s.cy, a->seq.au16[4]);
              sched_next_dmc_fetch(e, e->s.c.cy, "$4015 write dmcbufstate");
            }
            start_dmc(a);
          }
        } else {
          a->dmcen = false;
          sched_clear(e, SCHED_DMC_FETCH);
        }
        for (int i = 0; i < 4; ++i) {
          if (!(val & (1 << i))) { a->len.au16[i] = a->next_len.au16[i] = 0; }
        }
        a->update |= 0x1f;
        c->irq &= ~IRQ_DMC;
        goto apu;

      case 0x17: {  // Frame counter
        u8 odd = (e->s.c.cy / e->cpu_divider) & 1;
        DEBUG("Write $4017 => 0x%x (@cy: %" PRIu64 ") (odd=%u)\n", val, e->s.cy,
              (u32)odd);
        if (val & 0x40) { c->irq &= ~IRQ_FRAME; }
        a->state &= 1; // 3/4 cycles
        if (val & 0xc0) {
          sched_clear(e, SCHED_FRAME_IRQ);
        } else {
          if (e->ci.system == SYSTEM_PAL) {
            sched_at(e, SCHED_FRAME_IRQ,
                     e->s.c.cy + (val & 0x80 ? 20782 : 16626) * e->apu_divider +
                         (!a->state + 3) * e->cpu_divider, "$4017 write");
          } else {
            sched_at(e, SCHED_FRAME_IRQ,
                     e->s.c.cy + (val & 0x80 ? 18640 : 14914) * e->apu_divider +
                         (!a->state + 3) * e->cpu_divider, "$4017 write");
          }
        }
        goto apu;
      }

      apu: {
        static const char* bitnames[] = {
          "DDLCNNNN", "EPPPNSSS", "LLLLLLLL", "LLLLLHHH",
          "DDLCNNNN", "EPPPNSSS", "LLLLLLLL", "LLLLLHHH",
          "CRRRRRRR", "XXXXXXXX", "LLLLLLLL", "LLLLLHHH",
          "XXLCNNNN", "XXXXXXXX", "LXXXPPPP", "LLLLLXXX",
          "ILXXFFFF", "XDDDDDDD", "AAAAAAAA", "LLLLLLLL",
          "XXXXXXXX",
          "XXXDNTPP", "XXXXXXXX", "SDXXXXXX",
        };
        static int channels[] = {
          0, 0, 0, 0,
          1, 1, 1, 1,
          2, 2, 2, 2,
          3, 3, 3, 3,
          4, 4, 4, 4,
          5,
          5, 5, 5,
        };

        print_byte(addr, val, channels[addr-0x4000], bitnames[addr-0x4000]);
        a->reg[addr - 0x4000] = val;
        goto io;
      }

      case 0x14: {   // OAMDMA
        c->oam.hi = val;
        c->next_step = STEP_OAMDMA + !((e->s.c.cy / e->ppu_divider) & 1);
        goto io;
      }
      case 0x16:
        read_joyp(e, 0, true, val);
        goto io;
      default:
        e->mapper_write(e, addr, val);
        break;
    }
    break;
  }

  io:
    if (e->mapper_io_write) {
      e->mapper_io_write(e, addr, val);
    }
    break;

  case 6: case 7:
    e->mapper_prg_ram_write(e, addr, val);
    break;

  case 5: case 8: case 9: case 10: case 11: case 12: case 13: case 14: case 15:
    e->mapper_write(e, addr, val);
    break;
  }
}

static const char* s_loc_names[] = {
  "chr",
  "ntram",
  "ntram_ext",
  "exram",
  "fill",
};

static void update_ppu_bank(E *e, int index, u16 bank, PPUBankLoc loc) {
  DEBUG("  update_ppu_bank ix:%u bank:%u loc:%s\n", index, bank,
        s_loc_names[loc]);
  switch (loc) {
    case PPU_BANK_CHR:
      bank &= (e->ci.chr1k_banks - 1);
      e->ppu_map[index] = e->ci.chr_data + (bank << 10);
      e->ppu_map_write[index] =
          e->ci.chr_data_write + ((bank & CHRRAM1K_MASK) << 10);
      break;
    case PPU_BANK_NTRAM:     bank &=  1; goto ntram;
    case PPU_BANK_NTRAM_EXT: bank &= 15; goto ntram;
    case PPU_BANK_EXRAM:     bank =   2; goto ntram;
    case PPU_BANK_FILL:      bank =   3; goto ntram;
    ntram:
      e->ppu_map[index] = e->ppu_map_write[index] = e->s.p.ram + (bank << 10);
      break;
  }
}

static void update_ppu_bg_spr_bank(E *e, int index, u16 bgbank, u16 sprbank,
                                   PPUBankLoc loc) {
  DEBUG("  update_ppu_bg_spr_bank ix:%u bgbank:%u sprbank:%u loc:%s\n", index,
        bgbank, sprbank, s_loc_names[loc]);
  switch (loc) {
  case PPU_BANK_CHR:
    e->ppu_bg_map[index] =
        e->ci.chr_data + ((bgbank & (e->ci.chr1k_banks - 1)) << 10);
    e->ppu_spr_map[index] =
        e->ci.chr_data + ((sprbank & (e->ci.chr1k_banks - 1)) << 10);
    break;
  case PPU_BANK_NTRAM:     bgbank &=  1; sprbank &=  1; goto ntram;
  case PPU_BANK_NTRAM_EXT: bgbank &= 15; sprbank &= 15; goto ntram;
  case PPU_BANK_EXRAM:     bgbank =      sprbank  =  2; goto ntram;
  case PPU_BANK_FILL:      bgbank =      sprbank  =  3; goto ntram;
  ntram:
    e->ppu_bg_map[index] = e->s.p.ram + (bgbank << 10);
    e->ppu_spr_map[index] = e->s.p.ram + (sprbank << 10);
    break;
  }
}

static void update_nt_map_mirror(E *e) {
  u8 bank[4] = {0, 0, 0, 0};
  switch (e->s.p.mirror) {
  case MIRROR_HORIZONTAL:
    bank[0] = bank[1] = 0;
    bank[2] = bank[3] = 1;
    break;
  case MIRROR_VERTICAL:
    bank[0] = bank[2] = 0;
    bank[1] = bank[3] = 1;
    break;
  case MIRROR_SINGLE_0:
    bank[0] = bank[1] = bank[2] = bank[3] = 0;
    break;
  case MIRROR_SINGLE_1:
    bank[0] = bank[1] = bank[2] = bank[3] = 1;
    break;
  case MIRROR_FOUR_SCREEN:
    assert(0);
    break;
  }
  for (int i = 8; i < 16; ++i) {
    update_ppu_bank(e, i, bank[i & 3], PPU_BANK_NTRAM);
  }
}

static void update_nt_map_fourscreen(E *e) {
  for (int i = 8; i < 16; ++i) {
    update_ppu_bank(e, i, i & 3,
                    (i & 3) >= 2 ? PPU_BANK_NTRAM_EXT : PPU_BANK_NTRAM);
  }
}

static void update_nt_map_banking(E* e) {
  for (int i = 8; i < 16; ++i) {
    update_ppu_bank(e, i, e->s.m.ppu1k_bank[i], e->s.m.ppu1k_loc[i]);
  }
}

static void set_mirror(E *e, Mirror mirror) {
  ppu_sync(e, "set_mirror");
  e->s.p.mirror = mirror;
  e->mapper_update_nt_map(e);
}

static void update_chr1k_map(E* e) {
  ppu_sync(e, "update_chr1k_map");
  for (int i = 0; i < 8; ++i) {
    update_ppu_bank(e, i, e->s.m.ppu1k_bank[i], e->s.m.ppu1k_loc[i]);
  }

  for (int i = 0; i < 8; ++i) {
    update_ppu_bg_spr_bank(e, i, e->s.m.chr1k_bg_bank[i],
                           e->s.m.chr1k_spr_bank[i], e->s.m.ppu1k_loc[i]);
  }
}

static void set_chr1k_map(E *e, u16 bank0, u16 bank1, u16 bank2, u16 bank3,
                          u16 bank4, u16 bank5, u16 bank6, u16 bank7) {
  u16 banks[] = {bank0, bank1, bank2, bank3, bank4, bank5, bank6, bank7};
  for (int i = 0; i < 8; ++i) {
    banks[i] &= e->ci.chr1k_banks - 1;
  }
  memcpy(e->s.m.ppu1k_bank, banks, sizeof(banks));
  memcpy(e->s.m.chr1k_bg_bank, banks, sizeof(banks));
  memcpy(e->s.m.chr1k_spr_bank, banks, sizeof(banks));
  update_chr1k_map(e);
}

static void set_chr2k_map(E *e, u16 bank0, u16 bank1, u16 bank2, u16 bank3) {
  set_chr1k_map(e, bank0 * 2, bank0 * 2 + 1, bank1 * 2, bank1 * 2 + 1,
                bank2 * 2, bank2 * 2 + 1, bank3 * 2, bank3 * 2 + 1);
}

static void set_chr4k_map(E *e, u16 bank0, u16 bank1) {
  set_chr1k_map(e, bank0 * 4, bank0 * 4 + 1, bank0 * 4 + 2, bank0 * 4 + 3,
                bank1 * 4, bank1 * 4 + 1, bank1 * 4 + 2, bank1 * 4 + 3);
}

static void set_chr8k_map(E *e, u16 bank) {
  set_chr1k_map(e, bank * 8, bank * 8 + 1, bank * 8 + 2, bank * 8 + 3,
                bank * 8 + 4, bank * 8 + 5, bank * 8 + 6, bank * 8 + 7);
}

static void set_chr1k_bg_spr_map(E *e, u16 bank[8], u16 bg_bank[8],
                                 u16 spr_bank[8]) {
  for (int i = 0; i < 8; ++i) {
    bank[i] &= e->ci.chr1k_banks - 1;
    bg_bank[i] &= e->ci.chr1k_banks - 1;
    spr_bank[i] &= e->ci.chr1k_banks - 1;
  }
  memcpy(e->s.m.ppu1k_bank, bank, sizeof(u16[8]));
  memcpy(e->s.m.chr1k_bg_bank, bg_bank, sizeof(u16[8]));
  memcpy(e->s.m.chr1k_spr_bank, spr_bank, sizeof(u16[8]));
  update_chr1k_map(e);
}

static void update_prg8k_map(E* e) {
  for (size_t i = 0; i < ARRAY_SIZE(e->s.m.prg8k_bank); ++i) {
    if (e->s.m.prg_bank_is_prgram[i]) {
      u16 bank = e->s.m.prg8k_bank[i] & 7;
      e->prg_rom_map[i] = e->s.c.prg_ram + (bank << 13);
    } else {
      u16 bank = e->s.m.prg8k_bank[i] & (e->ci.prg8k_banks - 1);
      /* SEROM/SHROM/SH1ROM wire PRG A14 to CPU A14, including after reset or restore. */
      if (e->ci.mapper == 1 && e->ci.submapper == 5) bank = (u16)i;
      e->prg_rom_map[i] = e->ci.prg_data + (bank << 13);
    }
  }
}

static void set_prg8k_map(E *e, u16 bank0, u16 bank1, u16 bank2, u16 bank3) {
  u16 banks[] = {bank0, bank1, bank2, bank3};
  memcpy(e->s.m.prg8k_bank, banks, sizeof(e->s.m.prg8k_bank));
  update_prg8k_map(e);
}

static void set_prg16k_map(E *e, u16 bank0, u16 bank1) {
  bank0 &= (e->ci.prg16k_banks - 1);
  bank1 &= (e->ci.prg16k_banks - 1);
  set_prg8k_map(e, bank0 * 2, bank0 * 2 + 1, bank1 * 2, bank1 * 2 + 1);
}

static void set_prg32k_map(E *e, u16 bank) {
  bank &= (e->ci.prg32k_banks - 1);
  set_prg16k_map(e, bank * 2, bank * 2 + 1);
}

static void update_prgram_map(E* e) {
  u16 bank = e->s.m.prgram8k_bank;
  if (e->s.m.prg_ram_to_rom) {
    e->prg_ram_map = e->ci.prg_data + (bank << 13);
  } else {
    e->prg_ram_map = e->s.c.prg_ram + (bank << 13);
  }
}

static u8 mapper_read_open_bus(E* e, u16 addr) {
  return addr >= 0xfffa ? rom_read(e, addr) : e->s.c.open_bus;
}

static void set_prgram8k_map(E* e, u16 bank) {
  e->s.m.prgram8k_bank = bank & (e->ci.prgram8k_banks - 1);
  update_prgram_map(e);
}

static u8 mapper_prg_ram_read(E *e, u16 addr) {
  return e->ci.prgram_bytes && e->s.m.prg_ram_en ?
      e->prg_ram_map[addr & 0x1fff] : e->s.c.open_bus;
}

static void mapper_prg_ram_write(E *e, u16 addr, u8 val) {
  if (e->ci.prgram_bytes && e->s.m.prg_ram_en && e->s.m.prg_ram_write_en) {
    e->prg_ram_map[addr & 0x1fff] = val;
    e->s.m.prg_ram_updated = true;
  }
}

static void mapper0_write(E *e, u16 addr, u8 val) {}

static void mapper1_write(E *e, u16 addr, u8 val) {
  M* m = &e->s.m;
  if (addr < 0x8000) return;
  // The second write in a 6502 read/modify/write pair is ignored.
  if (e->s.c.cy - m->mmc1.last_write_cy <= e->cpu_divider) return;
  m->mmc1.last_write_cy = e->s.c.cy;
  if (val & 0x80) {
    m->mmc1.bits = 5;
    m->mmc1.data = 0;
    m->mmc1.ctrl |= 0xc;
    set_prg16k_map(e, m->prg_bank[0], e->ci.prg16k_banks - 1);
    return;
  }
  m->mmc1.data = (m->mmc1.data >> 1) | (val & 1) << 7;
  if (--m->mmc1.bits > 0) return;
  m->mmc1.bits = 5;
  m->mmc1.data >>= 3;

  switch (addr >> 13) {
    case 4:
      m->mmc1.ctrl = m->mmc1.data;
      set_mirror(e, m->mmc1.data & 3);
      break;
    case 5: case 6: {
      u8 bank = (addr >> 13) - 5;
      m->chr_bank[bank] = m->mmc1.data & (e->ci.chr4k_banks - 1);
      break;
    }
    case 7:
      assert(is_power_of_two(e->ci.prg16k_banks));
      m->prg_bank[0] = m->mmc1.data & 0xf & (e->ci.prg16k_banks - 1);
      m->prg_ram_en = !(m->mmc1.data & 0x10);
      break;
  }
  if (m->mmc1.ctrl & 0x10) { // CHR 4KiB banks
    set_chr4k_map(e, m->chr_bank[0], m->chr_bank[1]);
  } else { // CHR 8KiB banks
    set_chr8k_map(e, m->chr_bank[0] >> 1);
  }

  switch (m->mmc1.ctrl & 0xc) {
  case 0: case 4: // PRG 32KiB banks
    set_prg32k_map(e, m->prg_bank[0] >> 1);
    break;
  case 8: // bank0 is first, bank1 switches
    set_prg16k_map(e, 0, m->prg_bank[0]);
    break;
  case 12: // bank0 switches, bank1 is last
    set_prg16k_map(e, m->prg_bank[0],
                   ((e->ci.prg16k_banks - 1) & 0xf));
    break;
  }
}

static void mapper2_write(E *e, u16 addr, u8 val) {
  M* m = &e->s.m;
  if (addr < 0x8000) return;
  m->prg_bank[0] = val & (e->ci.prg16k_banks - 1);
  set_prg16k_map(e, m->prg_bank[0], e->ci.prg16k_banks - 1);
}

static void mapper3_write(E *e, u16 addr, u8 val) {
  M* m = &e->s.m;
  if (addr < 0x8000) return;
  m->chr_bank[0] = val & (e->ci.chr8k_banks - 1);
  set_chr8k_map(e, m->chr_bank[0]);
}

static void mapper4_write(E *e, u16 addr, u8 val) {
  M* m = &e->s.m;
  switch (addr >> 12) {
    case 8: case 9: { // Bank Select / Bank Data
      ppu_sync(e, "mapper4 write");
      if (addr & 1) {
        u8 reg = m->mmc3.bank_select & 7;
        if (reg <= 5) { // Set CHR bank
          m->chr_bank[reg] = val;
        } else { // Set PRG bank
          m->prg_bank[reg - 6] = val;
        }
      } else {
        m->mmc3.bank_select = val;
      }

      if (m->mmc3.bank_select & 0x80) {
        set_chr1k_map(e, m->chr_bank[2], m->chr_bank[3], m->chr_bank[4],
                      m->chr_bank[5], m->chr_bank[0] & ~1,
                      m->chr_bank[0] | 1, m->chr_bank[1] & ~1,
                      m->chr_bank[1] | 1);
      } else {
        set_chr1k_map(e, m->chr_bank[0] & ~1, m->chr_bank[0] | 1,
                      m->chr_bank[1] & ~1, m->chr_bank[1] | 1,
                      m->chr_bank[2], m->chr_bank[3], m->chr_bank[4],
                      m->chr_bank[5]);
      }
      if (m->mmc3.bank_select & 0x40) {
        set_prg8k_map(e, e->ci.prg8k_banks - 2, m->prg_bank[1],
                      m->prg_bank[0], e->ci.prg8k_banks - 1);
      } else {
        set_prg8k_map(e, m->prg_bank[0], m->prg_bank[1],
                      e->ci.prg8k_banks - 2, e->ci.prg8k_banks - 1);
      }
      break;
    }
    case 10: case 11: // Mirroring / PRG RAM enable
      if (addr & 1) {
        m->prg_ram_write_en = !(val & 0x40);
        m->prg_ram_en = !!(val & 0x80);
      } else {
        set_mirror(e, val & 1 ? MIRROR_HORIZONTAL : MIRROR_VERTICAL);
      }
      break;
    case 12: case 13: // IRQ latch / IRQ reload
      ppu_sync(e, "mapper4 latch");
      if (addr & 1) {
        m->mmc3.irq_reload = true;
        e->s.p.a12_irq_counter = 0;
      } else {
        m->mmc3.irq_latch = val;
      }
      break;
    case 14: case 15: // IRQ disable + acknowledge / IRQ enable
      ppu_sync(e, "mapper4 enable");
      m->mmc3.irq_enable = !!(addr & 1);
      if (!m->mmc3.irq_enable) e->s.c.irq &= ~IRQ_MAPPER;
      break;
  }
}

// Use actual PPU accesses instead of a scanline prediction table. Sync
// before the CPU samples an enabled IRQ, including while DMA is active.
static void mapper4_cpu_step(E* e) {
  if (e->s.m.mmc3.irq_enable) ppu_sync(e, "mapper4 step");
}

static void mapper4_on_ppu_addr_updated(E* e, u16 addr, Ticks cy, bool from_cpu) {
  M* m = &e->s.m;
  P* p = &e->s.p;
  bool low = (addr & 0x1000) == 0;
  if (p->a12_low) p->a12_low_count += cy - p->last_vram_access_cy;
  if (!low) {
    if (p->a12_low_count >= 10 * e->ppu_divider) {
      if (!p->a12_irq_counter || m->mmc3.irq_reload) {
        p->a12_irq_counter = m->mmc3.irq_latch;
        m->mmc3.irq_reload = false;
      } else {
        --p->a12_irq_counter;
      }
      if (!p->a12_irq_counter && m->mmc3.irq_enable) e->s.c.irq |= IRQ_MAPPER;
    }
    p->a12_low_count = 0;
  }
  p->a12_low = low;
  p->last_vram_access_cy = cy;
}

static inline u8 get_P(E *e, bool B) {
  return (e->s.c.N << 7) | (e->s.c.V << 6) | 0x20 | (B << 4) | (e->s.c.D << 3) |
         (e->s.c.I << 2) | (e->s.c.Z << 1) | (e->s.c.C << 0);
}

static inline void set_P(E *e, u8 val) {
  e->s.c.N = !!(val & 0x80);
  e->s.c.V = !!(val & 0x40);
  e->s.c.D = !!(val & 0x08);
  e->s.c.I = !!(val & 0x04);
  e->s.c.Z = !!(val & 0x02);
  e->s.c.C = !!(val & 0x01);
}

static inline void rol(u8 val, bool C, u8 *result, bool *out_c) {
  *out_c = !!(val & 0x80);
  *result = (val << 1) | C;
}


static inline void ror(u8 val, bool C, u8 *result, bool *out_c) {
  *out_c = !!(val & 0x01);
  *result = (val >> 1) | (C << 7);
}

static inline void set_next_step(E* e) {
  C* c = &e->s.c;
  if (c->has_reset) {
    c->next_step = STEP_RESET;
    DEBUG("     [%" PRIu64 "] setting next step for RESET\n", e->s.cy);
  } else if (c->has_nmi) {
    c->next_step = STEP_CALLVEC;
    DEBUG("     [%" PRIu64 "] setting next step for NMI\n", e->s.cy);
  } else if (c->has_irq) {
    c->next_step = STEP_CALLVEC;
    DEBUG("     [%" PRIu64 "] settings next step for IRQ\n", e->s.cy);
  }
}

static inline void finish_instr(C* c) {
  c->step = c->next_step;
  c->next_step = STEP_CPU_DECODE;
}

static inline void set_nz(C* c, u8 val) {
  c->Z = val == 0; c->N = !!(val & 0x80);
}

static inline void adc(C* c, u8 val) {
  u16 sum = c->A + val + c->C;
  c->C = sum >= 0x100;
  c->V = !!(~(c->A ^ val) & (val ^ sum) & 0x80);
  c->A = (u8)sum;
  set_nz(c, c->A);
}

static inline void bra(C* c, bool cond, u8 disp) {
  if (cond) {
    finish_instr(c);
  } else {
    c->T.lo = disp;
  }
}

static inline void check_irq(E* e) {
  C* c = &e->s.c;
  c->has_nmi = c->req_nmi;
  c->has_irq = (c->irq != 0) & !c->I;
  if (c->req_reset) {
    c->has_reset = true;
    c->req_reset = false;
  }
  if (c->has_nmi || c->has_irq || c->has_reset) {
    DEBUG("     [%" PRIu64 "] NMI (%u), IRQ (%u) or RESET (%u) requested\n",
          e->s.cy, c->has_nmi, c->has_irq, c->has_reset);
  }
}

static u8 rare_opcode(E* e, u8 busval) {
  C* c = &e->s.c;
  switch (c->opcode) {
    case 0x0b: case 0x2b:                               // ANC
      c->T.lo = (c->A &= busval);
      c->C = !!(c->T.lo & 0x80);
      break;
    case 0x58: c->I = 0; break;                         // CLI
    case 0x6b:                                          // ARR
      c->T.lo = c->A = (c->C << 7) | ((c->A & busval) >> 1);
      c->C = !!(c->T.lo & 0x40);
      c->V = c->C ^ ((c->T.lo >> 5) & 1);
      break;
    case 0x78: c->I = 1; break;                         // SEI
    case 0x83: case 0x87: case 0x8f: case 0x97:         // SAX
      busval = c->A & c->X; break;
    case 0x8b: c->T.lo = (c->A &= c->X & busval); break;  // ANE
    case 0x93: case 0x9f:                               // SHA
      busval = c->A & c->X & (c->T.hi + 1); break;
    case 0x9a: c->S = c->X; break;                      // TXS
    case 0x9b:                                          // SHS
      c->S = c->A & c->X;
      busval = c->S & (c->T.hi + 1); break;
    case 0x9c:
      busval = c->Y & (c->T.hi + 1);
      if (c->fixhi) { c->bus.hi = busval; }
      break;                                            // SHY
    case 0x9e:
      busval = c->X & (c->T.hi + 1);
      if (c->fixhi) {  c->bus.hi = busval; }
      break;                                            // SHX
    case 0xb8: c->V = 0; break;                         // CLV
    case 0xba: c->T.lo = c->X = c->S; break;              // TSX
    case 0xbb: c->A = c->X = c->S &= busval; break;     // TSX
    case 0xcb:                                          // AXS
      c->C = (c->A & c->X) >= busval;
      c->T.lo = (c->X = (c->A & c->X) - busval);
      break;
    case 0xd8: c->D = 0; break;                         // CLD
    case 0xf8: c->D = 1; break;                         // SED
    default: e->s.event |= EMULATOR_EVENT_INVALID_OPCODE; break;
  }
  return busval;
}

static void cpu0(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->PC;
  u8 busval = cpu_read(e, c->bus.val);
  c->PC.val++;
  c->step = s_opcode_loc[c->opcode = busval];
}
static void cpu1(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->PC;
  cpu_read(e, c->bus.val);
}
static void cpu2(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->PC;
  c->T.val = cpu_read(e, c->bus.val);
  ++c->PC.val;
}
static void cpu3(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->PC;
  c->T.hi = cpu_read(e, c->bus.val);
  ++c->PC.val;
}
static void cpu4(E* e) {
  C* c = &e->s.c;
  c->bus = c->PC;
  c->T.hi = cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->X, &c->T.lo);
  ++c->PC.val;
  if (!c->fixhi) { ++c->step; }
}
static void cpu5(E* e) {
  C* c = &e->s.c;
  c->bus = c->PC;
  c->T.hi = cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->X, &c->T.lo);
  ++c->PC.val;
}
static void cpu6(E* e) {
  C* c = &e->s.c;
  c->bus = c->PC;
  c->T.hi = cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->Y, &c->T.lo);
  ++c->PC.val;
  if (!c->fixhi) { ++c->step; }
}
static void cpu7(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->T;
  cpu_read(e, c->bus.val);
  c->T.hi += c->fixhi;
}
static void cpu8(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus.val = get_u16(1, c->S++);
  cpu_read(e, c->bus.val);
}
static void cpu9(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_read(e, c->PC.val);
  u16 result = c->PC.lo + (s8)c->T.lo;
  c->fixhi = result >> 8;
  c->PC.lo = (u8)result;
  if (!c->fixhi) {
    finish_instr(c);
  }
}
static void cpu10(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->PC.hi += c->fixhi;
  finish_instr(c);
}
static void cpu11(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->T;
  cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->X, &c->T.lo);
}
static void cpu12(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->T;
  cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->Y, &c->T.lo);
}
static void cpu13(E* e) {
  C* c = &e->s.c;
  ++c->bus.lo;
  c->T.hi = cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->Y, &c->T.lo);
  if (!c->fixhi) { ++c->step; }
}
static void cpu14(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus = c->T;
  c->T.val = cpu_read(e, c->bus.val);
}
static void cpu15(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  ++c->bus.lo;
  c->T.hi = cpu_read(e, c->bus.val);
}
static void cpu16(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->bus.val, c->T.lo);
  finish_instr(c);
}
static void cpu17(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus.val = get_u16(1, c->S++);
  c->T.val = cpu_read(e, c->bus.val);
  c->PC.lo = c->T.lo;
}
static void cpu18(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  adc(c, cpu_read(e, c->T.val));
  finish_instr(c);
}
static void cpu19(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A &= cpu_read(e, c->T.val);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu20(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->C = !!(c->T.lo & 0x80); c->T.lo <<= 1;
  set_nz(c, c->T.lo);
}
static void cpu21(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->T.val);
  c->N = !!(busval & 0x80);
  c->V = !!(busval & 0x40);
  c->Z = (c->A & busval) == 0;
  finish_instr(c);
}
static void cpu22(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->T.val);
  c->C = c->A >= busval;
  set_nz(c, c->A - busval);
  finish_instr(c);
}
static void cpu23(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->T.val);
  c->C = c->X >= busval;
  set_nz(c, c->X - busval);
  finish_instr(c);
}
static void cpu24(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->T.val);
  c->C = c->Y >= busval;
  set_nz(c,  c->Y - busval);
  finish_instr(c);
}
static void cpu25(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  --c->T.lo;
  set_nz(c, c->T.lo);
}
static void cpu26(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A ^= cpu_read(e, c->T.val);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu27(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  ++c->T.lo;
  set_nz(c, c->T.lo);
}
static void cpu28(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A = c->X = cpu_read(e, c->T.val);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu29(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A = cpu_read(e, c->T.val);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu30(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->X = cpu_read(e, c->T.val);
  set_nz(c, c->X);
  finish_instr(c);
}
static void cpu31(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->Y = cpu_read(e, c->T.val);
  set_nz(c, c->Y);
  finish_instr(c);
}
static void cpu32(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->C = !!(c->T.lo & 0x01); c->T.lo >>= 1;
  set_nz(c, c->T.lo);
}
static void cpu33(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->T.val);
  finish_instr(c);
}
static void cpu34(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  finish_instr(c);
}
static void cpu35(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A |= cpu_read(e, c->T.val);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu36(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  rol(c->T.lo, c->C, &c->T.lo, &c->C);
  set_nz(c, c->T.lo);
}
static void cpu37(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  ror(c->T.lo, c->C, &c->T.lo, &c->C);
  set_nz(c, c->T.lo);
}
static void cpu38(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  adc(c, ~cpu_read(e, c->T.val));
  finish_instr(c);
}
static void cpu39(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->bus = c->T;
  cpu_write(e, c->bus.val, rare_opcode(e, 0));
  finish_instr(c);
}
static void cpu40(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->T.val, c->A);
  finish_instr(c);
}
static void cpu41(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->T.val, c->X);
  finish_instr(c);
}
static void cpu42(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->T.val, c->Y);
  finish_instr(c);
}
static void cpu43(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  --c->T.lo;
}
static void cpu44(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->C = c->A >= c->T.lo;
  set_nz(c, c->A - c->T.lo);
  finish_instr(c);
}
static void cpu45(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  ++c->T.lo;
}
static void cpu46(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = c->T.lo;
  cpu_write(e, c->bus.val, busval);
  adc(c, ~busval);
  finish_instr(c);
}
static void cpu47(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->C = !!(c->T.lo & 0x80); c->T.lo <<= 1;
}
static void cpu48(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->A |= c->T.lo;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu49(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  rol(c->T.lo, c->C, &c->T.lo, &c->C);
}
static void cpu50(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->A &= c->T.lo;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu51(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->C = !!(c->T.lo & 0x01); c->T.lo >>= 1;
}
static void cpu52(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, c->bus.val, c->T.lo);
  c->A ^= c->T.lo;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu53(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  cpu_write(e, c->bus.val, c->T.lo);
  ror(c->T.lo, c->C, &c->T.lo, &c->C);
}
static void cpu54(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = c->T.lo;
  cpu_write(e, c->bus.val, busval);
  adc(c, busval);
  finish_instr(c);
}
static void cpu55(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, get_u16(1, c->S--), get_P(e, true));
  finish_instr(c);
}
static void cpu56(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A |= cpu_read(e, c->PC.val++);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu57(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->C = !!(c->A & 0x80);
  c->A <<= 1;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu58(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, c->N, cpu_read(e, c->PC.val++));
}
static void cpu59(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->C = 0;
  finish_instr(c);
}
static void cpu60(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(1, c->S);
  cpu_read(e, c->bus.val);
}
static void cpu61(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(1, c->S--);
  cpu_write(e, c->bus.val, c->PC.hi);
}
static void cpu62(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus.val = get_u16(1, c->S--);
  cpu_write(e, c->bus.val, c->PC.lo);
}
static void cpu63(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(1, c->S--);
  cpu_write(e, c->bus.val, c->PC.lo);
  if (c->req_nmi) {
    c->veclo = 0xfa;
    DEBUG("     [%" PRIu64 "] using NMI vec\n", e->s.cy);
  } else if (c->opcode == 0 || c->irq) {
    c->veclo = 0xfe;
    DEBUG("     [%" PRIu64 "] using IRQ vec\n", e->s.cy);
  }
  c->has_irq = false;
  c->has_nmi = false;
  c->has_reset = false;
  c->req_nmi = false;
}
static void cpu64(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(1, c->S--);
  cpu_write(e, c->bus.val, get_P(e, false));
}
static void cpu65(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(1, c->S--);
  cpu_write(e, c->bus.val, get_P(e, true));
}
static void cpu66(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  set_P(e, cpu_read(e, get_u16(1, c->S)));
  finish_instr(c);
}
static void cpu67(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A &= cpu_read(e, c->PC.val++);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu68(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  rol(c->A, c->C, &c->A, &c->C);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu69(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, !c->N, cpu_read(e, c->PC.val++));
}
static void cpu70(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->C = 1;
  finish_instr(c);
}
static void cpu71(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(1, c->S++);
  c->T.val = cpu_read(e, c->bus.val);
  set_P(e, c->T.lo);
}
static void cpu72(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->PC.hi = cpu_read(e, get_u16(1, c->S));
  finish_instr(c);
}
static void cpu73(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_write(e, get_u16(1, c->S--), c->A);
  finish_instr(c);
}
static void cpu74(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A ^= cpu_read(e, c->PC.val++);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu75(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->C = !!(c->A & 0x01);
  c->A >>= 1;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu76(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->PC.hi = cpu_read(e, c->PC.val);
  c->PC.lo = c->T.lo;
  finish_instr(c);
}
static void cpu77(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, c->V, cpu_read(e, c->PC.val++));
}
static void cpu78(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->bus = c->PC;
  rare_opcode(e, cpu_read(e, c->bus.val));
  finish_instr(c);
}
static void cpu79(E* e) {
  C* c = &e->s.c;
  check_irq(e);
  c->bus.val = get_u16(1, c->S);
  c->PC.hi = cpu_read(e, c->bus.val);
}
static void cpu80(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  ++c->PC.val;
  finish_instr(c);
}
static void cpu81(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A = cpu_read(e, get_u16(1, c->S));
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu82(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->PC.val++);
  adc(c, busval);
  finish_instr(c);
}
static void cpu83(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  ror(c->A, c->C, &c->A, &c->C);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu84(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  ++c->bus.lo;
  c->PC.hi = cpu_read(e, c->bus.val);
  c->PC.lo = c->T.lo;
  finish_instr(c);
}
static void cpu85(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, !c->V, cpu_read(e, c->PC.val++));
}
static void cpu86(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val++);
  finish_instr(c);
}
static void cpu87(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  set_nz(c, --c->Y);
  finish_instr(c);
}
static void cpu88(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->A = c->X;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu89(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, c->C, cpu_read(e, c->PC.val++));
}
static void cpu90(E* e) {
  C* c = &e->s.c;
  ++c->bus.lo;
  c->T.hi = cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->Y, &c->T.lo);
}
static void cpu91(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->A = c->Y;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu92(E* e) {
  C* c = &e->s.c;
  c->bus = c->PC;
  c->T.hi = cpu_read(e, c->bus.val);
  c->fixhi = add_overflow(c->T.lo, c->Y, &c->T.lo);
  ++c->PC.val;
}
static void cpu93(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->Y = cpu_read(e, c->PC.val++);
  set_nz(c, c->Y);
  finish_instr(c);
}
static void cpu94(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->X = cpu_read(e, c->PC.val++);
  set_nz(c, c->X);
  finish_instr(c);
}
static void cpu95(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->Y = c->A;
  set_nz(c, c->Y);
  finish_instr(c);
}
static void cpu96(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A = cpu_read(e, c->PC.val++);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu97(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  c->X = c->A;
  set_nz(c, c->X);
  finish_instr(c);
}
static void cpu98(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, !c->C, cpu_read(e, c->PC.val++));
}
static void cpu99(E* e) {
  C* c = &e->s.c;
  c->bus = c->PC;
  rare_opcode(e, cpu_read(e, c->bus.val));
  set_nz(c, c->T.lo);
  finish_instr(c);
}
static void cpu100(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->PC.val++);
  c->C = c->Y >= busval;
  set_nz(c, c->Y - busval);
  finish_instr(c);
}
static void cpu101(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  set_nz(c, ++c->Y);
  finish_instr(c);
}
static void cpu102(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->PC.val++);
  c->C = c->A >= busval;
  set_nz(c, c->A - busval);
  finish_instr(c);
}
static void cpu103(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  set_nz(c, --c->X);
  finish_instr(c);
}
static void cpu104(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, c->Z, cpu_read(e, c->PC.val++));
}
static void cpu105(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  u8 busval = cpu_read(e, c->PC.val++);
  c->C = c->X >= busval;
  set_nz(c, c->X - busval);
  finish_instr(c);
}
static void cpu106(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  adc(c, ~cpu_read(e, c->PC.val++));
  finish_instr(c);
}
static void cpu107(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  cpu_read(e, c->PC.val);
  set_nz(c, ++c->X);
  finish_instr(c);
}
static void cpu108(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  bra(c, !c->Z, cpu_read(e, c->PC.val++));
}
static void cpu109(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(0xff, c->veclo);
  c->I = 1;
  c->T.val = cpu_read(e, c->bus.val);
  c->PC.lo = c->T.lo;
}
static void cpu111(E* e) {
  C* c = &e->s.c;
  ++c->bus.lo;
  c->PC.hi = cpu_read(e, c->bus.val);
  finish_instr(c);
}
static void cpu112(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->bus.val = get_u16(c->oam.hi, 0);
  c->oam.lo = e->s.p.oamaddr;
}
static void cpu113(E* e) {
  C* c = &e->s.c;
  c->T.val = cpu_read(e, c->bus.val);
}
static void cpu114(E* e) {
  C* c = &e->s.c;
  oam_write(e, c->oam.lo++, c->T.lo);
  ++c->bus.lo;
}
static void cpu116(E* e) {
  C* c = &e->s.c;
  oam_write(e, c->oam.lo++, c->T.lo);
  ++c->bus.lo;
  finish_instr(c);
}
static void cpu117(E* e) {
}
static void cpu118(E* e) {
  apu_sync(e);
  C* c = &e->s.c;
  A* a = &e->s.a;
  e->s.a.dmcbuf = cpu_read(e, e->s.a.dmcaddr);
  c->step = c->dmc_step;
  e->s.a.dmcaddr = (e->s.a.dmcaddr + 1) | 0x8000;
  if (e->s.a.dmcbytes) {
    --e->s.a.dmcbytes;
  } else {
    start_dmc(&e->s.a);
    if (e->s.a.reg[0x10] & 0x40) {
      e->s.a.dmcen = true;
      u32 next =
          ((a->period.au16[4] + 1) * (7 - a->seq.au16[4]) + a->timer.au16[4]) *
              e->apu_divider +
          !(a->state & 1) * e->cpu_divider;
      DEBUG("!!! [%" PRIu64
            "] dmc read, period=%u seq=%u timer=%u state=%u next=%u\n",
            e->s.cy, a->period.au16[4], a->seq.au16[4], a->timer.au16[4],
            a->state, next);
      sched_next_dmc_fetch(e, e->s.cy, "dmc read");
    } else {
      DEBUG("DMC channel disabled (cy: %" PRIu64 ")\n", e->s.cy);
      e->s.a.dmcen = false;
      sched_clear(e, SCHED_DMC_FETCH);
      if (e->s.a.reg[0x10] & 0x80) {
        c->irq |= IRQ_DMC;
        DEBUG("  dmc irq!\n");
      }
    }
  }
  DEBUG(" DO dmcfetch=%u (cy: %" PRIu64
        ") (addr=>%04hx, bytes=>%u) (bufstate=%u=>2)\n",
        e->s.a.dmcbuf, e->s.cy, e->s.a.dmcaddr, e->s.a.dmcbytes,
        e->s.a.dmcbufstate);
  e->s.a.dmcbufstate = 2;
}
static void cpu119(E* e) {
  rare_opcode(e, 0);
}
static void cpu120(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A &= cpu_read(e, c->PC.val++);
  c->C = !!(c->A & 0x01);
  c->A >>= 1;
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu121(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->bus = c->PC;
  rare_opcode(e, cpu_read(e, c->bus.val));
  ++c->PC.val;
  set_nz(c, c->T.lo);
  finish_instr(c);
}
static void cpu122(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  c->A = c->X = cpu_read(e, c->PC.val++);
  set_nz(c, c->A);
  finish_instr(c);
}
static void cpu123(E* e) {
  C* c = &e->s.c;
  set_next_step(e);
  rare_opcode(e, 0);
  set_nz(c, c->T.lo);
  finish_instr(c);
}
static void cpu125(E* e) {
  C* c = &e->s.c;
  c->bus.val = get_u16(1, c->S--);
  c->veclo = 0xfc;
  c->has_irq = false;
  c->has_nmi = false;
  c->has_reset = false;
  c->req_nmi = false;
}
static void cpu126(E* e) {
  C* c = &e->s.c;
  --c->S;
}

static void cpu_step(E *e) {
  static void (*const s_cpu_funcs[])(E*) = {
      &cpu0,   &cpu1,   &cpu2,   &cpu3,   &cpu4,   &cpu5,   &cpu6,   &cpu7,
      &cpu8,   &cpu9,   &cpu10,  &cpu11,  &cpu12,  &cpu13,  &cpu14,  &cpu15,
      &cpu16,  &cpu17,  &cpu18,  &cpu19,  &cpu20,  &cpu21,  &cpu22,  &cpu23,
      &cpu24,  &cpu25,  &cpu26,  &cpu27,  &cpu28,  &cpu29,  &cpu30,  &cpu31,
      &cpu32,  &cpu33,  &cpu34,  &cpu35,  &cpu36,  &cpu37,  &cpu38,  &cpu39,
      &cpu40,  &cpu41,  &cpu42,  &cpu43,  &cpu44,  &cpu45,  &cpu46,  &cpu47,
      &cpu48,  &cpu49,  &cpu50,  &cpu51,  &cpu52,  &cpu53,  &cpu54,  &cpu55,
      &cpu56,  &cpu57,  &cpu58,  &cpu59,  &cpu60,  &cpu61,  &cpu62,  &cpu63,
      &cpu64,  &cpu65,  &cpu66,  &cpu67,  &cpu68,  &cpu69,  &cpu70,  &cpu71,
      &cpu72,  &cpu73,  &cpu74,  &cpu75,  &cpu76,  &cpu77,  &cpu78,  &cpu79,
      &cpu80,  &cpu81,  &cpu82,  &cpu83,  &cpu84,  &cpu85,  &cpu86,  &cpu87,
      &cpu88,  &cpu89,  &cpu90,  &cpu91,  &cpu92,  &cpu93,  &cpu94,  &cpu95,
      &cpu96,  &cpu97,  &cpu98,  &cpu99,  &cpu100, &cpu101, &cpu102, &cpu103,
      &cpu104, &cpu105, &cpu106, &cpu107, &cpu108, &cpu109, &cpu109, &cpu111,
      &cpu112, &cpu113, &cpu114, &cpu113, &cpu116, &cpu117, &cpu118, &cpu119,
      &cpu120, &cpu121, &cpu122, &cpu123, &cpu39,  &cpu125, &cpu126,
  };

  if (e->mapper_cpu_step) {
    e->mapper_cpu_step(e);
  }

  C* c = &e->s.c;
  if (c->bits >= ARRAY_SIZE(s_cpu_funcs)) {
    e->s.event |= EMULATOR_EVENT_INVALID_OPCODE;
    return;
  }
  s_cpu_funcs[c->bits](e);
  if (c->step >= ARRAY_SIZE(s_opcode_bits)) {
    e->s.event |= EMULATOR_EVENT_INVALID_OPCODE;
    return;
  }
  c->bits = s_opcode_bits[c->step++];
}

// Determine how many cycles to stall:
// * 4 cycles if it falls on a CPU read cycle.
// * 3 cycles if it falls on a single CPU write cycle (or the second write
//   of a double CPU write).
// * 4 cycles if it falls on the first write of a double CPU write cycle.[4]
// * 2 cycles if it occurs during an OAM DMA, or on the $4014 write cycle
//   that triggers the OAM DMA.
// * 1 cycle if it occurs on the second-last OAM DMA cycle.
// * 3 cycles if it occurs on the last OAM DMA cycle.
//
// Write cycles: 16,20,25,27,32,36,37,39..55,61..65,73
//  4 - First write:20,25,27,32,36,37,43,45,47,49,51,53,61,63
//  3 - Second (or only) write:16,39..42,44,46,48,50,52,54,55,62,64,65,73
//  2 - OAM DMA:112,113,114
//  1 - Second last OAM DMA: 115
//  3 - Last OAM DMA: 116
static const u8 s_dmc_stall[] = {
    4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 3, 4, 4, 4, 4, 4, 4, 4, 4,
    4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 3, 3, 3, 3, 4, 3, 4, 3, 4, 3, 4,
    3, 4, 3, 4, 3, 3, 4, 4, 4, 4, 4, 4, 3, 4, 3, 3, 4, 4, 4, 4, 4, 4, 4, 3, 4,
    4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4,
    4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 4, 2, 2, 2, 1, 3, 4, 4, 4, 4, 4, 4, 4, 3,
    4, 4,  /* Reset steps 125 and 126 are reads, not writes. */
};

static const u16 s_opcode_loc[256] = {
    1,   7,   0,  12,  19,  21,  23,  27,  31,  33,  34,  35,  36,  39,  42,  47,
   52,  55,   0,  60,  67,  70,  73,  78,  83,  84,  88,  89,  95,  99, 103, 109,
  115, 120,   0, 125, 132, 134, 136, 140, 144, 147, 148,  35, 149, 152, 155, 160,
  165, 168,   0, 173,  67, 180, 183, 188, 193, 194,  88, 198,  95, 204, 208, 214,
  220, 225,   0, 230,  19, 237, 239, 243, 247, 249, 250, 251, 252, 254, 257, 262,
  267, 270,   0, 275,  67, 282, 285, 290, 295, 296,  88, 300,  95, 306, 310, 316,
  322, 327,   0, 332,  19, 339, 341, 345, 349, 352, 353,  35, 354, 358, 361, 366,
  371, 374,   0, 379,  67, 386, 389, 394, 295, 399,  88, 403,  95, 409, 413, 419,
  425, 426, 425, 431, 436, 438, 440, 442, 444, 425, 445,  35, 446, 449, 452, 455,
  458, 461,   0, 466, 471, 474, 477, 480, 483, 484, 295, 488, 492, 496, 488, 488,
  500, 501, 506, 507, 512, 514, 516, 518, 520, 521, 522, 523, 524, 527, 530, 533,
  536, 539,   0, 544, 549, 552, 555, 558, 295, 561, 565, 566, 570, 574, 578, 582,
  586, 587, 425, 592, 599, 601, 603, 607, 611, 612, 613,  35, 614, 617, 620, 625,
  630, 633,   0, 638,  67, 645, 648, 653, 295, 658,  88, 662,  95, 668, 672, 678,
  684, 685, 425, 690, 697, 699, 701, 705, 709, 710,  88, 710, 711, 714, 717, 722,
  727, 730,   0, 735,  67, 742, 745, 750, 295, 755,  88, 759,  95, 765, 769, 775,
};

static const u8 s_opcode_bits[] = {
  119,                         /* 0x02 - HLT*/
  2, 61, 63, 65, 109, 111,     /* 0x00 - BRK*/
  2, 11, 14, 15, 35,           /* 0x01 - ORA (nn,x)*/
  2, 11, 14, 15, 14, 47, 48,   /* 0x03 - SLO (nn,x)*/
  2, 33,                       /* 0x04 - NOP nn*/
  2, 35,                       /* 0x05 - ORA nn*/
  2, 14, 20, 16,               /* 0x06 - ASL nn*/
  2, 14, 47, 48,               /* 0x07 - SLO nn*/
  1, 55,                       /* 0x08 - PHP*/
  56,                          /* 0x09 - ORA #nn*/
  57,                          /* 0x0a - ASL*/
  121,                         /* 0x0b - ANC #nn*/
  2, 3, 33,                    /* 0x0c - NOP nnnn*/
  2, 3, 35,                    /* 0x0d - ORA nnnn*/
  2, 3, 14, 20, 16,            /* 0x0e - ASL nnnn*/
  2, 3, 14, 47, 48,            /* 0x0f - SLO nnnn*/
  58, 9, 10,                   /* 0x10 - BPL*/
  2, 14, 13, 7, 35,            /* 0x11 - ORA (nn),y*/
  2, 14, 90, 7, 14, 47, 48,    /* 0x13 - SLO (nn),y*/
  2, 11, 33,                   /* 0x14 - NOP nn,x*/
  2, 11, 35,                   /* 0x15 - ORA nn,x*/
  2, 11, 14, 20, 16,           /* 0x16 - ASL nn,x*/
  2, 11, 14, 47, 48,           /* 0x17 - SLO nn,x*/
  59,                          /* 0x18 - CLC*/
  2, 6, 7, 35,                 /* 0x19 - ORA nnnn,y*/
  34,                          /* 0x1a - NOP*/
  2, 92, 7, 14, 47, 48,        /* 0x1b - SLO nnnn,y*/
  2, 4, 7, 33,                 /* 0x1c - NOP nnnn,x*/
  2, 4, 7, 35,                 /* 0x1d - ORA nnnn,x*/
  2, 5, 7, 14, 20, 16,         /* 0x1e - ASL nnnn,x*/
  2, 5, 7, 14, 47, 48,         /* 0x1f - SLO nnnn,x*/
  2, 60, 61, 62, 76,           /* 0x20 - JSR*/
  2, 11, 14, 15, 19,           /* 0x21 - AND (nn,x)*/
  2, 11, 14, 15, 14, 49, 50,   /* 0x23 - RLA (nn,x)*/
  2, 21,                       /* 0x24 - BIT nn*/
  2, 19,                       /* 0x25 - AND nn*/
  2, 14, 36, 16,               /* 0x26 - ROL nn*/
  2, 14, 49, 50,               /* 0x27 - RLA nn*/
  1, 8, 66,                    /* 0x28 - PLP*/
  67,                          /* 0x29 - AND #nn*/
  68,                          /* 0x2a - ROL*/
  2, 3, 21,                    /* 0x2c - BIT nnnn*/
  2, 3, 19,                    /* 0x2d - AND nnnn*/
  2, 3, 14, 36, 16,            /* 0x2e - ROL nnnn*/
  2, 3, 14, 49, 50,            /* 0x2f - RLA nnnn*/
  69, 9, 10,                   /* 0x30 - BMI*/
  2, 14, 13, 7, 19,            /* 0x31 - AND (nn),y*/
  2, 14, 90, 7, 14, 49, 50,    /* 0x33 - RLA (nn),y*/
  2, 11, 19,                   /* 0x35 - AND nn,x*/
  2, 11, 14, 36, 16,           /* 0x36 - ROL nn,x*/
  2, 11, 14, 49, 50,           /* 0x37 - RLA nn,x*/
  70,                          /* 0x38 - SEC*/
  2, 6, 7, 19,                 /* 0x39 - AND nnnn,y*/
  2, 92, 7, 14, 49, 50,        /* 0x3b - RLA nnnn,y*/
  2, 4, 7, 19,                 /* 0x3d - AND nnnn,x*/
  2, 5, 7, 14, 36, 16,         /* 0x3e - ROL nnnn,x*/
  2, 5, 7, 14, 49, 50,         /* 0x3f - RLA nnnn,x*/
  1, 8, 71, 17, 72,            /* 0x40 - RTI*/
  2, 11, 14, 15, 26,           /* 0x41 - EOR (nn,x)*/
  2, 11, 14, 15, 14, 51, 52,   /* 0x43 - SRE (nn,x)*/
  2, 26,                       /* 0x45 - EOR nn*/
  2, 14, 32, 16,               /* 0x46 - LSR nn*/
  2, 14, 51, 52,               /* 0x47 - SRE nn*/
  1, 73,                       /* 0x48 - PHA*/
  74,                          /* 0x49 - EOR #nn*/
  75,                          /* 0x4a - LSR*/
  120,                         /* 0x4b - ASR #nn*/
  2, 76,                       /* 0x4c - JMP*/
  2, 3, 26,                    /* 0x4d - EOR nnnn*/
  2, 3, 14, 32, 16,            /* 0x4e - LSR nnnn*/
  2, 3, 14, 51, 52,            /* 0x4f - SRE nnnn*/
  77, 9, 10,                   /* 0x50 - BVC*/
  2, 14, 13, 7, 26,            /* 0x51 - EOR (nn),y*/
  2, 14, 90, 7, 14, 51, 52,    /* 0x53 - SRE (nn),y*/
  2, 11, 26,                   /* 0x55 - EOR nn,x*/
  2, 11, 14, 32, 16,           /* 0x56 - LSR nn,x*/
  2, 11, 14, 51, 52,           /* 0x57 - SRE nn,x*/
  78,                          /* 0x58 - CLI*/
  2, 6, 7, 26,                 /* 0x59 - EOR nnnn,y*/
  2, 92, 7, 14, 51, 52,        /* 0x5b - SRE nnnn,y*/
  2, 4, 7, 26,                 /* 0x5d - EOR nnnn,x*/
  2, 5, 7, 14, 32, 16,         /* 0x5e - LSR nnnn,x*/
  2, 5, 7, 14, 51, 52,         /* 0x5f - SRE nnnn,x*/
  1, 8, 17, 79, 80,            /* 0x60 - RTS*/
  2, 11, 14, 15, 18,           /* 0x61 - ADC (nn,x)*/
  2, 11, 14, 15, 14, 53, 54,   /* 0x63 - RRA (nn,x)*/
  2, 18,                       /* 0x65 - ADC nn*/
  2, 14, 37, 16,               /* 0x66 - ROR nn*/
  2, 14, 53, 54,               /* 0x67 - RRA nn*/
  1, 8, 81,                    /* 0x68 - PLA*/
  82,                          /* 0x69 - ADC #nn*/
  83,                          /* 0x6a - ROR*/
  2, 3, 14, 84,                /* 0x6c - JMP ()*/
  2, 3, 18,                    /* 0x6d - ADC nnnn*/
  2, 3, 14, 37, 16,            /* 0x6e - ROR nnnn*/
  2, 3, 14, 53, 54,            /* 0x6f - RRA nnnn*/
  85, 9, 10,                   /* 0x70 - BVS*/
  2, 14, 13, 7, 18,            /* 0x71 - ADC (nn),y*/
  2, 14, 90, 7, 14, 53, 54,    /* 0x73 - RRA (nn),y*/
  2, 11, 18,                   /* 0x75 - ADC nn,x*/
  2, 11, 14, 37, 16,           /* 0x76 - ROR nn,x*/
  2, 11, 14, 53, 54,           /* 0x77 - RRA nn,x*/
  2, 6, 7, 18,                 /* 0x79 - ADC nnnn,y*/
  2, 92, 7, 14, 53, 54,        /* 0x7b - RRA nnnn,y*/
  2, 4, 7, 18,                 /* 0x7d - ADC nnnn,x*/
  2, 5, 7, 14, 37, 16,         /* 0x7e - ROR nnnn,x*/
  2, 5, 7, 14, 53, 54,         /* 0x7f - RRA nnnn,x*/
  86,                          /* 0x80 - NOP #nn*/
  2, 11, 14, 15, 40,           /* 0x81 - STA (nn,x)*/
  2, 11, 14, 15, 39,           /* 0x83 - SAX (nn,x)*/
  2, 42,                       /* 0x84 - STY nn*/
  2, 40,                       /* 0x85 - STA nn*/
  2, 41,                       /* 0x86 - STX nn*/
  2, 39,                       /* 0x87 - SAX nn*/
  87,                          /* 0x88 - DEY*/
  88,                          /* 0x8a - TXA*/
  2, 3, 42,                    /* 0x8c - STY nnnn*/
  2, 3, 40,                    /* 0x8d - STA nnnn*/
  2, 3, 41,                    /* 0x8e - STX nnnn*/
  2, 3, 39,                    /* 0x8f - SAX nnnn*/
  89, 9, 10,                   /* 0x90 - BCC*/
  2, 14, 90, 7, 40,            /* 0x91 - STA (nn),y*/
  2, 14, 90, 7, 39,            /* 0x93 - SHA (nn),y*/
  2, 11, 42,                   /* 0x94 - STY nn,x*/
  2, 11, 40,                   /* 0x95 - STA nn,x*/
  2, 12, 41,                   /* 0x96 - STX nn,y*/
  2, 12, 39,                   /* 0x97 - SAX nn,y*/
  91,                          /* 0x98 - TYA*/
  2, 92, 7, 40,                /* 0x99 - STA nnnn,y*/
  2, 92, 7, 39,                /* 0x9b - SHS nnnn,y*/
  2, 5, 7, 39,                 /* 0x9c - SHY nnnn,x*/
  2, 5, 7, 40,                 /* 0x9d - STA nnnn,x*/
  93,                          /* 0xa0 - LDY #nn*/
  2, 11, 14, 15, 29,           /* 0xa1 - LDA (nn,x)*/
  94,                          /* 0xa2 - LDX #nn*/
  2, 11, 14, 15, 28,           /* 0xa3 - LAX (nn,x)*/
  2, 31,                       /* 0xa4 - LDY nn*/
  2, 29,                       /* 0xa5 - LDA nn*/
  2, 30,                       /* 0xa6 - LDX nn*/
  2, 28,                       /* 0xa7 - LAX nn*/
  95,                          /* 0xa8 - TAY*/
  96,                          /* 0xa9 - LDA #nn*/
  97,                          /* 0xaa - TAX*/
  122,                         /* 0xab - LXA #nn*/
  2, 3, 31,                    /* 0xac - LDY nnnn*/
  2, 3, 29,                    /* 0xad - LDA nnnn*/
  2, 3, 30,                    /* 0xae - LDX nnnn*/
  2, 3, 28,                    /* 0xaf - LAX nnnn*/
  98, 9, 10,                   /* 0xb0 - BCS*/
  2, 14, 13, 7, 29,            /* 0xb1 - LDA (nn),y*/
  2, 14, 13, 7, 28,            /* 0xb3 - LAX (nn),y*/
  2, 11, 31,                   /* 0xb4 - LDY nn,x*/
  2, 11, 29,                   /* 0xb5 - LDA nn,x*/
  2, 12, 30,                   /* 0xb6 - LDX nn,y*/
  2, 12, 28,                   /* 0xb7 - LAX nn,y*/
  2, 6, 7, 29,                 /* 0xb9 - LDA nnnn,y*/
  99,                          /* 0xba - TSX*/
  2, 6, 7, 123,                /* 0xbb - LAS nnnn,y*/
  2, 4, 7, 31,                 /* 0xbc - LDY nnnn,x*/
  2, 4, 7, 29,                 /* 0xbd - LDA nnnn,x*/
  2, 6, 7, 30,                 /* 0xbe - LDX nnnn,y*/
  2, 6, 7, 28,                 /* 0xbf - LAX nnnn,y*/
  100,                         /* 0xc0 - CPY #nn*/
  2, 11, 14, 15, 22,           /* 0xc1 - CMP (nn,x)*/
  2, 11, 14, 15, 14, 43, 44,   /* 0xc3 - DCP (nn,x)*/
  2, 24,                       /* 0xc4 - CPY nn*/
  2, 22,                       /* 0xc5 - CMP nn*/
  2, 14, 25, 16,               /* 0xc6 - DEC nn*/
  2, 14, 43, 44,               /* 0xc7 - DCP nn*/
  101,                         /* 0xc8 - INY*/
  102,                         /* 0xc9 - CMP #nn*/
  103,                         /* 0xca - DEX*/
  2, 3, 24,                    /* 0xcc - CPY nnnn*/
  2, 3, 22,                    /* 0xcd - CMP nnnn*/
  2, 3, 14, 25, 16,            /* 0xce - DEC nnnn*/
  2, 3, 14, 43, 44,            /* 0xcf - DCP nnnn*/
  104, 9, 10,                  /* 0xd0 - BNE*/
  2, 14, 13, 7, 22,            /* 0xd1 - CMP (nn),y*/
  2, 14, 90, 7, 14, 43, 44,    /* 0xd3 - DCP (nn),y*/
  2, 11, 22,                   /* 0xd5 - CMP nn,x*/
  2, 11, 14, 25, 16,           /* 0xd6 - DEC nn,x*/
  2, 11, 14, 43, 44,           /* 0xd7 - DCP nn,x*/
  2, 6, 7, 22,                 /* 0xd9 - CMP nnnn,y*/
  2, 92, 7, 14, 43, 44,        /* 0xdb - DCP nnnn,y*/
  2, 4, 7, 22,                 /* 0xdd - CMP nnnn,x*/
  2, 5, 7, 14, 25, 16,         /* 0xde - DEC nnnn,x*/
  2, 5, 7, 14, 43, 44,         /* 0xdf - DCP nnnn,x*/
  105,                         /* 0xe0 - CPX #nn*/
  2, 11, 14, 15, 38,           /* 0xe1 - SBC (nn,x)*/
  2, 11, 14, 15, 14, 45, 46,   /* 0xe3 - ISB (nn,x)*/
  2, 23,                       /* 0xe4 - CPX nn*/
  2, 38,                       /* 0xe5 - SBC nn*/
  2, 14, 27, 16,               /* 0xe6 - INC nn*/
  2, 14, 45, 46,               /* 0xe7 - ISB nn*/
  107,                         /* 0xe8 - INX*/
  106,                         /* 0xe9 - SBC #nn*/
  2, 3, 23,                    /* 0xec - CPX nnnn*/
  2, 3, 38,                    /* 0xed - SBC nnnn*/
  2, 3, 14, 27, 16,            /* 0xee - INC nnnn*/
  2, 3, 14, 45, 46,            /* 0xef - ISB nnnn*/
  108, 9, 10,                  /* 0xf0 - BEQ*/
  2, 14, 13, 7, 38,            /* 0xf1 - SBC (nn),y*/
  2, 14, 90, 7, 14, 45, 46,    /* 0xf3 - ISB (nn),y*/
  2, 11, 38,                   /* 0xf5 - SBC nn,x*/
  2, 11, 14, 27, 16,           /* 0xf6 - INC nn,x*/
  2, 11, 14, 45, 46,           /* 0xf7 - ISB nn,x*/
  2, 6, 7, 38,                 /* 0xf9 - SBC nnnn,y*/
  2, 92, 7, 14, 45, 46,        /* 0xfb - ISB nnnn,y*/
  2, 4, 7, 38,                 /* 0xfd - SBC nnnn,x*/
  2, 5, 7, 14, 27, 16,         /* 0xfe - INC nnnn,x*/
  2, 5, 7, 14, 45, 46,         /* 0xff - ISB nnnn,x*/

  0,                           /* decode */
  1, 1, 61, 63, 64, 109, 111,  /* nmi, irq */
  1, 1, 126, 125, 126, 109, 111, /* reset */

  /* oam dma */
#define OAMDMA_RW 113, 114
#define OAMDMA_RW5 OAMDMA_RW, OAMDMA_RW, OAMDMA_RW, OAMDMA_RW, OAMDMA_RW
#define OAMDMA_RW25 OAMDMA_RW5, OAMDMA_RW5, OAMDMA_RW5, OAMDMA_RW5, OAMDMA_RW5
#define OAMDMA_RW100 OAMDMA_RW25, OAMDMA_RW25, OAMDMA_RW25, OAMDMA_RW25
  112,        112, // 2 cycles to init busaddr
  OAMDMA_RW100, OAMDMA_RW100, OAMDMA_RW25, OAMDMA_RW25, OAMDMA_RW5, // 255
  115,       116, // final byte, and fetch next instr

  117, 117, 117, 118, /* DMC */
};

/* Same iNES and NES 2.0 board limits as RomIdentify. Bank masks require
 * power-of-two sizes. A zero CHR count allocates 8 KiB of CHR RAM. */
static bool supported_board(u8 mapper, unsigned prg, unsigned chr) {
  if (!prg || !is_power_of_two(prg) || !is_power_of_two(chr)) return false;
  switch (mapper) {
    case 0: return prg <= 2 && chr <= 1;
    case 1: return prg >= 2 && prg <= 16 && chr <= 16;
    case 2: return prg >= 2 && prg <= 16 && !chr;
    case 3: return prg <= 2 && chr && chr <= 4;
    case 4: return prg >= 2 && prg <= 32 && chr <= 32;
    case 7:
    case 71: return prg >= 2 && prg <= 16 && !chr;
    case 11: return prg >= 2 && prg <= 8 && chr && chr <= 16;
    case 66: return prg >= 2 && prg <= 8 && chr && chr <= 4;
    case 94:
    case 180: return prg >= 2 && prg <= 8 && !chr;
    default: return false;
  }
}

/* Only power-of-two boards fitting our address lines can be banked. */
static unsigned bank_count(u8 low, unsigned high, unsigned shift) {
  if (!high) return low;
  unsigned exponent = low >> 2;
  if (high != 15 || (low & 3) || exponent < shift || exponent > 19) return ~0u;
  return 1u << (exponent - shift);
}

static Result set_rom_file_data(E *e, const FileData *rom) {
  if (!rom || !rom->data || rom->size < 16) return ERROR;
  u8 *h = rom->data;
  if (memcmp(h, "NES\x1a", 4)) return ERROR;
  unsigned mapper = (h[7] & 0xf0) | (h[6] >> 4), sub = h[8] >> 4;
  bool nes2 = (h[7] & 15) == 8, trainer = (h[6] & 4) != 0;
  bool four = (h[6] & 8) != 0, battery = (h[6] & 2) != 0;
  unsigned prg = h[4], chr = h[5], offset = trainer ? 528 : 16;
  if (four && mapper != 4) return ERROR;
  if (nes2) {
    prg = bank_count(h[4], h[9] & 15, 14);
    chr = bank_count(h[5], h[9] >> 4, 13);
    bool bf9097 = mapper == 71 && sub == 1 && prg <= 8 && !h[10];
    bool fixed_mmc1 = mapper == 1 && sub == 5 && prg == 2 && chr && !h[10];
    bool discrete = sub <= 2 && (mapper == 2 || mapper == 3 || mapper == 7 || mapper == 11);
    if ((h[8] & 15) || (sub && !bf9097 && !fixed_mmc1 && !discrete)) return ERROR;
    if (battery ? h[10] != 0x70 : (h[10] != 7 && (trainer || h[10]))) return ERROR;
    if (h[11] != (chr ? 0 : 7) || h[12] > 2 || h[13] || h[14] || h[15] > 1) return ERROR;
  } else {
    if ((h[7] & 15) || h[8] > 1 || h[9] > 1) return ERROR;
    for (int i = 10; i < 16; ++i) if (h[i]) return ERROR;
  }
  if (!supported_board(mapper, prg, chr) ||
      rom->size != offset + prg * 16384u + chr * 8192u) return ERROR;
  u8 *prg_data = h + offset;
  u8 *chr_data = chr ? prg_data + prg * 16384u : e->s.p.chr_ram;
  if (!chr) chr = 1;
  e->ci = (CartInfo){
    .mapper = mapper, .submapper = sub, .is_nes2_0 = nes2, .has_trainer = trainer,
    .system = (nes2 ? h[12] : h[9]) == 1 ? SYSTEM_PAL : SYSTEM_NTSC,
    .mirror = four ? MIRROR_FOUR_SCREEN : (h[6] & 1) ? MIRROR_VERTICAL : MIRROR_HORIZONTAL,
    .has_bat_ram = battery,
    .prg_data = prg_data,
    .prg8k_banks = prg * 2, .prg16k_banks = prg, .prg32k_banks = prg / 2,
    .prgram8k_banks = 1, .prgram512b_banks = 16, .prgram_bytes = nes2 && !h[10] ? 0 : 8192,
    .chr_data = chr_data,
    .chr_data_write = e->s.p.chr_ram,
    .chr1k_banks = chr * 8, .chr2k_banks = chr * 4,
    .chr4k_banks = chr * 2, .chr8k_banks = chr,
  };
  return OK;
}

static void discrete_write(E *e, u16 addr, u8 val) {
  if (addr < 0x8000) return;
  if (e->ci.submapper == 2) val &= e->prg_rom_map[(addr >> 13) & 3][addr & 0x1fff];
  switch (e->ci.mapper) {
    case 2: mapper2_write(e, addr, val); break;
    case 3: mapper3_write(e, addr, val); break;
    case 7:
      set_prg32k_map(e, val & 7);
      set_mirror(e, val & 16 ? MIRROR_SINGLE_1 : MIRROR_SINGLE_0);
      break;
    case 11:
      set_prg32k_map(e, val & 3);
      set_chr8k_map(e, val >> 4);
      break;
    case 66:
      set_prg32k_map(e, (val >> 4) & 3);
      set_chr8k_map(e, val & 3);
      break;
    case 71:
      if (addr >= 0xc000) {
        set_prg16k_map(e, val & (e->ci.submapper == 1 ? 7 : 15), e->ci.prg16k_banks - 1);
      } else if (addr < 0xa000 && e->ci.submapper == 1) {
        set_mirror(e, val & 16 ? MIRROR_SINGLE_1 : MIRROR_SINGLE_0);
      }
      break;
    case 94: set_prg16k_map(e, (val >> 2) & 7, e->ci.prg16k_banks - 1); break;
    case 180: set_prg16k_map(e, 0, val & 7); break;
  }
}

static Result init_mapper(E *e) {
  set_prgram8k_map(e, 0);
  e->s.m.prg_ram_en = e->s.m.prg_ram_write_en = true;
  e->mapper_prg_ram_read = mapper_prg_ram_read;
  e->mapper_prg_ram_write = mapper_prg_ram_write;
  e->mapper_update_nt_map = e->ci.mirror == MIRROR_FOUR_SCREEN ?
      update_nt_map_fourscreen : update_nt_map_mirror;
  e->mapper_read = mapper_read_open_bus;

  set_mirror(e, e->ci.mirror);
  switch (e->ci.mapper) {
    case 0: e->mapper_write = mapper0_write; break;
    case 1:
      e->mapper_write = mapper1_write;
      e->s.m.mmc1.ctrl = 0xc | e->ci.mirror;
      e->s.m.mmc1.bits = 5;
      e->s.m.chr_bank[1] = 1;
      break;
    case 2: case 3: case 71: case 94: case 180:
      e->mapper_write = discrete_write;
      if (e->ci.mapper == 71 && e->ci.submapper == 1) set_mirror(e, MIRROR_SINGLE_0);
      break;
    case 7: case 11: case 66:
      e->mapper_write = discrete_write;
      set_prg32k_map(e, 0);
      set_chr8k_map(e, 0);
      if (e->ci.mapper == 7) set_mirror(e, MIRROR_SINGLE_0);
      return OK;
    case 4:
      e->mapper_write = mapper4_write;
      e->mapper_on_ppu_addr_updated = mapper4_on_ppu_addr_updated;
      e->mapper_on_chr_read = mapper4_on_ppu_addr_updated;
      e->mapper_cpu_step = mapper4_cpu_step;
      e->s.m.mmc3.irq_reload = true;
      set_chr1k_map(e, 0, 1, 0, 1, 0, 0, 0, 0);
      set_prg8k_map(e, 0, 0, e->ci.prg8k_banks - 2, e->ci.prg8k_banks - 1);
      return OK;
    default: return ERROR;
  }
  set_chr8k_map(e, 0);
  set_prg16k_map(e, 0, e->ci.prg16k_banks - 1);
  return OK;
}

/* Little Goosey: accept only reset / frame-boundary snapshots. Host pointers,
 * IO callbacks and bank pointers always belong to the current emulator. */
bool emulator_restore_frame(E* e, const S* s) {
  if (!e || !s) return false;
  const C* c = &s->c;
  const P* p = &s->p;
  const Spr* spr = &p->spr;
  const A* a = &s->a;
  const M* m = &s->m;
  if (s->cy > (UINT64_MAX >> 1) || p->cy != s->cy ||
      s->cy - c->cy > e->cpu_divider || s->cy - a->cy > e->cpu_divider ||
      (c->cy % e->cpu_divider) || (a->cy % e->cpu_divider)) return false;
  if (!s->cy) {
    if (s->event || p->state || p->fbidx || spr->state || spr->s || spr->d) return false;
  } else if (s->event != EMULATOR_EVENT_NEW_FRAME ||
             p->state < 241 * 341 + 3 || p->state > 241 * 341 + 6 ||
             p->fbidx != SCREEN_WIDTH * SCREEN_HEIGHT) return false;
  for (int i = 0; i < SCHED_COUNT; ++i) if (s->sc.when[i] <= s->cy) return false;
  if (!c->step || c->step > ARRAY_SIZE(s_opcode_bits) ||
      c->bits != s_opcode_bits[c->step-1] || c->dmc_step >= STEP_DMC) return false;
  switch (c->next_step) {
    case STEP_CPU_DECODE: case STEP_CALLVEC: case STEP_RESET:
    case STEP_OAMDMA: case STEP_OAMDMA+1: break;
    default: return false;
  }
  /* Check the byte representations before reading any _Bool. */
#define VALID_BOOL(x) (*(const unsigned char*)&(x) <= 1)
  if (!VALID_BOOL(c->C) || !VALID_BOOL(c->Z) || !VALID_BOOL(c->I) ||
      !VALID_BOOL(c->D) || !VALID_BOOL(c->V) || !VALID_BOOL(c->N) ||
      !VALID_BOOL(c->req_nmi) || !VALID_BOOL(c->req_reset) ||
      !VALID_BOOL(c->has_nmi) || !VALID_BOOL(c->has_irq) || !VALID_BOOL(c->has_reset) ||
      !VALID_BOOL(c->reset_active) || !VALID_BOOL(c->read_input) ||
      !VALID_BOOL(p->enabled) || !VALID_BOOL(p->next_enabled) || !VALID_BOOL(p->w) ||
      !VALID_BOOL(p->a12_low) || !VALID_BOOL(p->toggled_rendering_near_skipped_cycle) ||
      !VALID_BOOL(spr->spr0) || !VALID_BOOL(spr->any_active) || !VALID_BOOL(spr->next_any_active) ||
      !VALID_BOOL(a->trireload) || !VALID_BOOL(a->dmcen) || !VALID_BOOL(a->dmcfetch) ||
      !VALID_BOOL(s->j.S) || !VALID_BOOL(m->prg_ram_en) || !VALID_BOOL(m->prg_ram_write_en) ||
      !VALID_BOOL(m->prg_ram_updated) || !VALID_BOOL(m->prg_ram_to_rom) ||
      !VALID_BOOL(m->is_mmc5_ex_attr_mode)) return false;
  for (int i = 0; i < 2; ++i) {
    if (s->j.port[i].type != CONTROLLER_JOYPAD || !VALID_BOOL(s->j.port[i].trigger) ||
        a->swshift.au16[i] > 7 || a->seq.au16[i] > 7) return false;
  }
  for (int i = 0; i < 4; ++i)
    if (!VALID_BOOL(m->prg_bank_is_prgram[i]) || m->prg_bank_is_prgram[i]) return false;
  if (e->ci.mapper == 4 &&
      (!VALID_BOOL(m->mmc3.irq_enable) || !VALID_BOOL(m->mmc3.irq_reload))) return false;
#undef VALID_BOOL
  if (a->seq.au16[2] > 31 || a->seq.au16[4] > 7 || a->dmcbufstate > 2 ||
      p->x > 7 || (p->bgmask && p->bgmask != 15) ||
      spr->state > 25 || spr->s > 32 || spr->d > 32 ||
      (unsigned)p->mirror > MIRROR_FOUR_SCREEN ||
      (p->mirror == MIRROR_FOUR_SCREEN && e->ci.mirror != MIRROR_FOUR_SCREEN)) return false;
  if (m->prgram8k_bank || m->prg_ram_to_rom || m->is_mmc5_ex_attr_mode ||
      (e->ci.mapper == 1 && (!m->mmc1.bits || m->mmc1.bits > 5))) return false;
  for (int i = 0; i < 8; ++i)
    if (spr->pal.au8[i] > 28 || m->ppu1k_loc[i] != PPU_BANK_CHR) return false;
  memcpy(&e->s, s, sizeof(*s));
  sched_update_next(e);
  update_prg8k_map(e);
  update_prgram_map(e);
  update_chr1k_map(e);
  e->mapper_update_nt_map(e);
  return true;
}

static Result init_emulator(E *e, const EInit *init) {
  S* s = &e->s;
  ZERO_MEMORY(*s);
  if (e->ci.has_trainer) memcpy(s->c.prg_ram + 0x1000, e->ci.prg_data - 512, 512);
  CHECK(SUCCESS(init_mapper(e)));
  init_ppu_steps(e);
  CHECK(e->ppu_steps != NULL);
  u64 frame_irq = 0;
  switch (e->ci.system) {
    case SYSTEM_NTSC:
      e->master_ticks_per_second = 21477272;
      e->master_ticks_per_frame = 357366;
      e->cpu_ticks_per_second = 1789773;
      e->ppu_divider = 4;
      e->cpu_divider = 12;
      e->apu_divider = 24;
      frame_irq = 29828 * e->cpu_divider;
      break;
    case SYSTEM_PAL:
      e->master_ticks_per_second = 26601712;
      e->master_ticks_per_frame = 531960;
      e->cpu_ticks_per_second = 1662607;
      e->ppu_divider = 5;
      e->cpu_divider = 16;
      e->apu_divider = 32;
      frame_irq = 532032;
      break;
    case SYSTEM_DENDY:
      e->master_ticks_per_second = 26601712;
      e->master_ticks_per_frame = 531960;
      e->cpu_ticks_per_second = 1773448;
      e->ppu_divider = 5;
      e->cpu_divider = 15;
      e->apu_divider = 30;
      frame_irq = 0; // ???
      break;
  }
  s->c.opcode = 1; // anything but 0, so it isn't interpreted as BRK.
  s->c.I = true;
  s->c.step = STEP_RESET;
  s->c.next_step = STEP_CPU_DECODE;
  s->c.bits = s_opcode_bits[s->c.step++];
  // Triangle volume is always full; disabled by len counter or linear counter.
  s->a.vol.af32[2] = 1;
  s->a.cvol.au32[2] = ~0;
  s->a.noise = 1;
  // DMC channel should never have playback stopped.
  s->a.period.au16[4] = 213;
  s->a.len.au16[4] = s->a.next_len.au16[4] = 1;
  s->a.halt.au16[4] = s->a.next_halt.au16[4] = ~0;
  s->a.play_mask.au16[4] = ~0;
  // Default to all channels unmuted.
  s->a.swmute_mask = v128_bcast_u16(~0);
  s->a.state = 4;
  sched_init(e);
  sched_at(e, SCHED_FRAME_IRQ, frame_irq, "init");
  sched_next_frame(e, e->s.c.cy, true, "initial");

  return OK;
  ON_ERROR_RETURN;
}

static Result init_audio_buffer(Emulator* e, u32 frequency, u32 frames) {
  AudioBuffer* audio_buffer = &e->audio_buffer;
  audio_buffer->frames = frames;
  size_t buffer_size = (frames + AUDIO_BUFFER_EXTRA_FRAMES);
  audio_buffer->data = xmalloc(buffer_size * sizeof(f32));
  CHECK_MSG(audio_buffer->data != NULL, "Audio buffer allocation failed.\n");
  audio_buffer->end = audio_buffer->data + buffer_size;
  audio_buffer->position = audio_buffer->data;
  audio_buffer->frequency = frequency;
  audio_buffer->bufferi = 0;
  return OK;
  ON_ERROR_RETURN;
}

E *emulator_new(const EInit *init) {
  E *e = NULL;
  if (posix_memalign((void**)&e, 16, sizeof(E))) return NULL;
  ZERO_MEMORY(*e);
  CHECK(SUCCESS(set_rom_file_data(e, &init->rom)));
  CHECK(SUCCESS(init_emulator(e, init)));
  CHECK(
      SUCCESS(init_audio_buffer(e, init->audio_frequency, init->audio_frames)));
  return e;
error:
  emulator_delete(e);
  return NULL;
}

void emulator_delete(E *e) {
  if (e) {
    xfree(e->audio_buffer.data);
    xfree(e->ppu_steps);
    xfree(e);
  }
}

void emulator_set_joypad_callback(E *e, JoypadCallback callback,
                                  void *user_data) {
  e->joypad_info.callback = callback;
  e->joypad_info.user_data = user_data;
}

JoypadCallbackInfo emulator_get_joypad_callback(E *e) { return e->joypad_info; }

void emulator_set_config(E *e, const EConfig *config) { e->config = *config; }

EConfig emulator_get_config(E *e) { return e->config; }

FrameBuffer *emulator_get_frame_buffer(E *e) { return &e->frame_buffer; }

AudioBuffer *emulator_get_audio_buffer(E *e) { return &e->audio_buffer; }

Ticks emulator_get_ticks(E *e) { return e->s.cy; }

u32 audio_buffer_get_frames(AudioBuffer *audio_buffer) {
  return (u32)(audio_buffer->position - audio_buffer->data);
}

EEvent emulator_step(E* e) {
  return emulator_run_until(e, e->s.cy + e->ppu_divider);
}

static void emulator_substep_loop(E *e, Ticks check_ticks) {
  sched_at(e, SCHED_RUN_UNTIL, check_ticks, "substep loop");
  while (e->s.event == 0 && e->s.cy < check_ticks) {
    sched_run(e);
  }
  apu_sync(e);
}

EEvent emulator_run_until(E *e, Ticks until_ticks) {
  AudioBuffer* ab = &e->audio_buffer;
  if (audio_buffer_get_frames(ab) >= ab->frames) {
    // Move extra frames down.
    f32 *end = ab->data + ab->frames;
    assert(ab->position >= end);
    u32 extra_frames = (u32)(ab->position - end);
    memmove(ab->data, end, extra_frames * sizeof(f32));
    ab->position = ab->data + extra_frames;
  }
  e->s.event = 0;

  assert(audio_buffer_get_frames(ab) < ab->frames);
  u64 frames_left = ab->frames - audio_buffer_get_frames(ab);
  Ticks max_audio_ticks =
      e->s.cy +
      (u32)DIV_CEIL(frames_left * e->master_ticks_per_second, ab->frequency) +
      5;
  Ticks check_ticks = MIN(until_ticks, max_audio_ticks);
  u32 old_freq_counter = ab->freq_counter;
  emulator_substep_loop(e, check_ticks);
  if (audio_buffer_get_frames(ab) >= ab->frames) {
    e->s.event |= EMULATOR_EVENT_AUDIO_BUFFER_FULL;
  }
  if (e->s.cy >= until_ticks) {
    e->s.event |= EMULATOR_EVENT_UNTIL_TICKS;
  }
  return e->s.event;
}

void emulator_set_reset(E* e, bool set) {
  if (e->s.c.reset_active && !set) {
    e->s.c.req_reset = true;
  }
  e->s.c.reset_active = set;
}

void emulator_toggle_reset(E* e) {
  emulator_set_reset(e, !e->s.c.reset_active);
}

void emulator_schedule_reset_change(E* e, Ticks at) {
  if (at != ~0ull) {
    sched_at(e, SCHED_RESET_CHANGE, at, "reset change");
  } else {
    sched_clear(e, SCHED_RESET_CHANGE);
  }
}
