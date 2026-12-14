/* SPDX-License-Identifier: GPL-3.0-only */
#include <mgba/internal/gba/sio/lockstep.h>
#include <mgba/internal/gb/sio/lockstep.h>
#include "ga_local_link.h"

typedef struct {
    union {
        struct GBASIOLockstep gba;
        struct GBSIOLockstep gb;
    } cable;
    struct GBASIOLockstepNode gba[2];
    struct GBSIOLockstepNode gb[2];
    bool is_gba;
    uint32_t clock_offset;
    unsigned clock_seat;
    int64_t debt;
    unsigned waiting;
    ga_core* boards[2];
    unsigned attached;
} Pair;

static Pair* pair(struct mLockstep* bus) { return bus->context; }
static bool signal_peer(struct mLockstep* bus, unsigned mask) {
    pair(bus)->waiting &= ~mask;
    return true;
}
static bool wait_peer(struct mLockstep* bus, unsigned mask) {
    pair(bus)->waiting = mask;
    return true;
}
static void add_cycles(struct mLockstep* bus, int id, int32_t n) {
    /* Only the clock source grants GB cycles. The idle listener's own
     * increments must not accumulate as credit for a future master. */
    Pair* p = pair(bus);
    if (!p->is_gba && p->clock_seat != (unsigned)p->gb[0].id) {
        /* The first callback after a swap reports time scheduled in the
         * previous role. Neither that time nor the old credit transfers. */
        p->clock_seat = p->gb[0].id;
        p->debt = 0;
    } else if (p->is_gba || id == 0) {
        p->debt += n;
    }
}
static int32_t unused_cycles(struct mLockstep* bus, int id);
static int32_t use_cycles(struct mLockstep* bus, int id, int32_t n) {
    (void)id;
    pair(bus)->debt -= n;
    return unused_cycles(bus, id);
}
static int32_t unused_cycles(struct mLockstep* bus, int id) {
    (void)id;
    int64_t d = pair(bus)->debt;
    return d < INT32_MIN ? INT32_MIN : d > INT32_MAX ? INT32_MAX : (int32_t)d;
}
static void detach_peer(struct mLockstep* bus, int id) {
    (void)id;
    pair(bus)->waiting = 0;
    pair(bus)->debt = 0;
}
static void disconnect_pair(void* opaque);
static void* connect_pair(ga_core* first, ga_core* second) {
    if (!first || !second || first == second || !first->core || !second->core ||
        first->platform != second->platform) return NULL;
    Pair* p = calloc(1, sizeof(*p));
    if (!p) return NULL;
    ga_core** boards = p->boards;
    boards[0] = first;
    boards[1] = second;
    /* A new cable synchronizes from now. After running disconnected, the
     * emulators' absolute clocks may differ by several complete frames. */
    p->clock_offset = (uint32_t)mTimingCurrentTime(first->core->timing) -
                      (uint32_t)mTimingCurrentTime(second->core->timing);
    p->is_gba = boards[0]->platform == mPLATFORM_GBA;
    struct mLockstep* bus = p->is_gba ? &p->cable.gba.d : &p->cable.gb.d;
    mLockstepInit(bus);
    if (p->is_gba) GBASIOLockstepInit(&p->cable.gba);
    else GBSIOLockstepInit(&p->cable.gb);
    bus->context = p;
    bus->signal = signal_peer;
    bus->wait = wait_peer;
    bus->addCycles = add_cycles;
    bus->useCycles = use_cycles;
    bus->unusedCycles = unused_cycles;
    bus->unload = detach_peer;
    for (int i=0; i<2; ++i) {
        if (p->is_gba) {
            GBASIOLockstepNodeCreate(&p->gba[i]);
            if (!GBASIOLockstepAttachNode(&p->cable.gba, &p->gba[i])) goto fail;
            struct GBA* gba = boards[i]->core->board;
            GBASIOSetDriver(&gba->sio, &p->gba[i].d, SIO_MULTI);
        } else {
            GBSIOLockstepNodeCreate(&p->gb[i]);
            if (!GBSIOLockstepAttachNode(&p->cable.gb, &p->gb[i])) goto fail;
            struct GB* gb = boards[i]->core->board;
            GBSIOSetDriver(&gb->sio, &p->gb[i].d);
        }
        ++p->attached;
    }
    return p;
fail:
    disconnect_pair(p);
    return NULL;
}
static void disconnect_pair(void* opaque) {
    Pair* p = opaque;
    if (!p) return;
    ga_core** boards = p->boards;
    while (p->attached) {
        unsigned i = --p->attached;
        if (p->is_gba) {
            struct GBA* gba = boards[i]->core->board;
            GBASIOSetDriver(&gba->sio, NULL, SIO_MULTI);
            GBASIOLockstepDetachNode(&p->cable.gba, &p->gba[i]);
        } else {
            struct GB* gb = boards[i]->core->board;
            GBSIOSetDriver(&gb->sio, NULL);
            GBSIOLockstepDetachNode(&p->cable.gb, &p->gb[i]);
        }
    }
    struct mLockstep* bus = p->is_gba ? &p->cable.gba.d : &p->cable.gb.d;
    mLockstepDeinit(bus);
    free(p);
}

/* Alternate at hardware events, not whole frames. Compare clocks modulo
 * 2^32 and bound both lateness and total work if a peer stops responding. */
static int run_pair(void* opaque, const ga_input_state in[2]) {
    Pair* p = opaque;
    if (!p || p->attached != 2 || !in) return GA_ERR_STATE;
    struct mCore* a = p->boards[0]->core;
    struct mCore* b = p->boards[1]->core;
    a->setKeys(a, in[0].buttons & 0x3ffu);
    b->setKeys(b, in[1].buttons & 0x3ffu);
    unsigned frames[2] = {0, 0};
    for (int step = 0; step < 32768; ++step) {
        /* On GB either endpoint can request the internal clock. mGBA swaps
         * node IDs on that write, while UI seats (input, saves) stay fixed.
         * Re-evaluate after every runLoop so a wait runs the actual peer. */
        unsigned master = !p->is_gba && p->gb[0].id != 0;
        uint32_t delta = (uint32_t)mTimingCurrentTime(a->timing) -
                         (uint32_t)mTimingCurrentTime(b->timing) - p->clock_offset;
        if (master) delta = 0u - delta;
        bool run_peer = p->waiting || (delta && delta < 0x80000000u && p->debt >= 0);
        unsigned i = master ^ run_peer;
        struct mCore* target = i ? b : a;
        uint32_t before = target->frameCounter(target);
        target->runLoop(target);
        if (before == target->frameCounter(target)) continue;
        if (++frames[i] > 2) return GA_ERR_STATE;
        emit_audio(p->boards[i]);
        emit_video(p->boards[i]);
        if (frames[0] && frames[1]) return GA_OK;
    }
    return GA_ERR_STATE;
}

GA_EXPORT const ga_local_link* ga_query_local_link(uint32_t version, uint32_t size) {
    static const ga_local_link cable = { connect_pair, run_pair, disconnect_pair };
    return version == 1 && size == sizeof(cable) ? &cable : NULL;
}
