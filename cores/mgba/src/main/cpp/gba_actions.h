/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * Decode into a detached mGBA set. No live slot or guest memory is touched
 * until every operation in the selected dialect has passed validation. */
#ifndef GA_GBA_ACTIONS_H
#define GA_GBA_ACTIONS_H

#include <mgba/internal/gba/cheats.h>
#include <gba/cheats/gameshark.h>
#include <gba/cheats/parv3.h>
#include <limits.h>
#include <string.h>

enum {
    GA_GBA_CB = 4,
    GA_GBA_GS_V12 = 5,
    GA_GBA_GS_V12_RAW = 6,
    GA_GBA_AR_V3 = 7,
    GA_GBA_AR_V3_RAW = 8,
    GA_GBA_AUTO = 9,
    GA_GBA_V12 = 10,
    GA_GBA_V3 = 11,
    GA_CHEAT_CHECK = 0x100,
    GA_ACTION_LINES = 128,
    GA_ACTION_WRITES = 1024
};

static int hexval(char ch) {
    if (ch >= '0' && ch <= '9') return ch - '0';
    if (ch >= 'A' && ch <= 'F') return ch - 'A' + 10;
    if (ch >= 'a' && ch <= 'f') return ch - 'a' + 10;
    return -1;
}

static bool ga_work_range(uint32_t start, uint64_t end) {
    return (start >= 0x02000000u && end <= 0x02040000u) ||
           (start >= 0x03000000u && end <= 0x03008000u);
}

// The GBA bus rounds halfword/word stores down. Preserve the exact RAW byte
// address, including unaligned fields, without touching adjacent bytes.
static bool ga_raw_line(struct mCheatSet* set, const char* line) {
    size_t n = strlen(line);
    if ((n != 11 && n != 13 && n != 17) || line[8] != ':') return false;
    uint32_t address = 0, width = (uint32_t)(n - 9) / 2;
    for (size_t i = 0; i < n; ++i) {
        if (i == 8) continue;
        int digit = hexval(line[i]);
        if (digit < 0) return false;
        if (i < 8) address = (address << 4) | (unsigned)digit;
    }
    if (!ga_work_range(address, (uint64_t)address + width) ||
        !mCheatAddLine(set, line, GBA_CHEAT_VBA)) return false;
    if (address % width) {
        size_t first = mCheatListSize(&set->list) - 1;
        uint32_t value = set->list.vector[first].operand;
        mCheatListResize(&set->list, width - 1);
        if (!set->list.vector) return false;
        for (uint32_t i = 0; i < width; ++i)
            set->list.vector[first + i] = (struct mCheat){ .type = CHEAT_ASSIGN, .width = 1,
                .address = address + i, .operand = (value >> (8 * i)) & 0xffu, .repeat = 1 };
    }
    return true;
}

static bool ga_narrow_signed(const struct mCheat* op) {
    return (op->width == 1 || op->width == 2) &&
           (op->type == CHEAT_IF_LT || op->type == CHEAT_IF_GT);
}

// mCheatRefresh reads bytes and halfwords zero-extended. For a signed V3
// comparison, compare magnitudes only when the signs match. Different signs
// either skip the comparison (pass) or skip the entire guarded body (fail).
// Keep ELSE on a final always-true guard so both pass paths skip it.
static void ga_signed_guard(struct mCheat* dst, struct mCheat op) {
    const unsigned sign = op.width == 1 ? 0x80u : 0x8000u;
    const bool negative = (op.operand & sign) != 0;
    const bool greater = op.type == CHEAT_IF_GT;
    dst[1] = op;
    dst[1].type = greater ? CHEAT_IF_UGT : CHEAT_IF_ULT;
    if (op.negativeRepeat) {
        dst[2] = op;
        dst[2].type = CHEAT_IF_NAND;
        dst[2].operand = 0;
        dst[1].negativeRepeat = 0;
        ++dst[1].repeat;
    }
    dst[0] = op;
    dst[0].type = negative ? CHEAT_IF_UGT : CHEAT_IF_ULT;
    dst[0].operand = negative ? sign - 1 : sign;
    dst[0].negativeRepeat = 0;
    dst[0].repeat = greater != negative ? 1 + dst[1].repeat : 1;
}

// mCheatRefresh adds signed int32_t values. Lower V3 word additions to two
// halfword adds with carry, and materialize word slides with unsigned math.
// Keep branches indexed by decoded instructions, including both sides of ELSE.
static bool ga_word_ops(struct mCheatList* list) {
    const size_t n = mCheatListSize(list);
    if (n > GA_ACTION_LINES) return false;
    size_t pos[GA_ACTION_LINES + 1] = { 0 };
    for (size_t i = 0; i < n; ++i) {
        struct mCheat* op = &list->vector[i];
        if (op->repeat == 1) op->operandOffset = 0;
        size_t count = 1;
        if (ga_narrow_signed(op)) {
            count = op->negativeRepeat ? 3 : 2;
        } else if (op->width == 4 && op->type == CHEAT_ADD) {
            if (op->repeat != 1 || op->address % 4 || !ga_work_range(op->address, (uint64_t)op->address + 4)) return false;
            count = 4;
        } else if (op->width == 4 && op->type == CHEAT_ASSIGN && op->operandOffset) {
            count = op->repeat;
            if (!count || count > GA_ACTION_WRITES || op->addressOffset < 0 ||
                !ga_work_range(op->address, (uint64_t)op->address + 4 + (count - 1) * (uint64_t)op->addressOffset)) return false;
        }
        pos[i + 1] = pos[i] + count;
        if (pos[i + 1] > GA_ACTION_WRITES + 3 * n) return false;
    }
    if (pos[n] == n) return true;
    mCheatListResize(list, pos[n] - n);
    if (!list->vector) return false;
    for (size_t i = n; i--;) {
        struct mCheat op = list->vector[i];
        struct mCheat* dst = &list->vector[pos[i]];
        if (op.type == CHEAT_ADD && op.width == 4) {
            op.width = 2;
            const unsigned low = op.operand & 0xffffu;
            dst[0] = op; dst[0].type = CHEAT_IF_UGT; dst[0].operand = 0xffffu - low;
            dst[1] = op; dst[1].address += 2; dst[1].operand = 1;
            dst[2] = dst[1]; dst[2].operand = op.operand >> 16;
            dst[3] = op; dst[3].operand = low;
        } else if (op.type == CHEAT_ASSIGN && op.width == 4 && op.operandOffset) {
            for (uint32_t j = 0; j < op.repeat; ++j)
                dst[j] = (struct mCheat){ .type = CHEAT_ASSIGN, .width = 4, .repeat = 1,
                    .address = op.address + j * op.addressOffset, .operand = op.operand + j * op.operandOffset };
        } else {
            if (op.type >= CHEAT_IF_EQ) {
                if ((uint64_t)op.repeat + op.negativeRepeat > n - i - 1) return false;
                size_t middle = i + 1 + op.repeat;
                op.repeat = pos[middle] - pos[i + 1];
                op.negativeRepeat = pos[middle + op.negativeRepeat] - pos[middle];
            }
            if (ga_narrow_signed(&op)) ga_signed_guard(dst, op);
            else *dst = op;
        }
    }
    return true;
}

static bool ga_action_safe(const struct GBACheatSet* s) {
    const size_t n = mCheatListSize(&s->d.list);
    if (!n || s->hook || s->incompletePatch || mCheatPatchListSize(&s->d.romPatches) ||
        s->currentBlock != COMPLETE || s->incompleteCheat != COMPLETE || s->remainingAddresses) return false;
    unsigned writes = 0;
    for (size_t i = 0; i < n; ++i) {
        const struct mCheat* op = mCheatListGetConstPointer(&s->d.list, i);
        const uint32_t width = op->width;
        if ((width != 1 && width != 2 && width != 4) || op->address % width || !op->repeat) return false;
        if (width < 4 && op->operand >= (1u << (width * 8))) return false;
        uint64_t end = (uint64_t)op->address + width;
        switch (op->type) {
        case CHEAT_ASSIGN:
        case CHEAT_OR:
        case CHEAT_AND:
        case CHEAT_ADD:
            if (op->repeat > GA_ACTION_WRITES - writes || op->addressOffset < 0 ||
                op->addressOffset % width || op->operandOffset < 0) return false;
            // mGBA adds to signed 32-bit intermediates, including after the last write.
            if ((op->type == CHEAT_ADD && width == 4) ||
                (int64_t)(int32_t)op->operand + (int64_t)op->repeat * op->operandOffset > INT32_MAX) return false;
            end += (uint64_t)(op->repeat - 1) * op->addressOffset;
            writes += op->repeat;
            break;
        case CHEAT_IF_EQ: case CHEAT_IF_NE:
        case CHEAT_IF_LT: case CHEAT_IF_GT:
        case CHEAT_IF_ULT: case CHEAT_IF_UGT:
        case CHEAT_IF_AND: case CHEAT_IF_NAND:
            if ((uint64_t)op->repeat + op->negativeRepeat > n - i - 1) return false;
            // Common CB, GS and AR button guards read 16-bit KEYINPUT.
            // This exception applies only to comparisons, never to writes.
            if (op->address == 0x04000130u && width == 2) continue;
            break;
        default:
            return false;
        }
        if (!ga_work_range(op->address, end)) return false;
    }
    return writes > 0;
}

/* mCheatRefresh skips ELSE only when it *executes* the last true-side
 * operation. A false NEXT/NEXT_TWO can jump over that operation. Insert
 * one private zero-iteration marker after the validated true side so all
 * its exit paths meet there. User-provided zero counts remain invalid.
 * Full blocks cannot nest, so later insertions never change earlier spans. */
static bool ga_close_branches(struct mCheatList* list) {
    for (size_t i = mCheatListSize(list); i--;) {
        const struct mCheat* op = &list->vector[i];
        if (op->type < CHEAT_IF_EQ || !op->negativeRepeat) continue;
        size_t boundary = i + 1 + op->repeat;
        mCheatListEnsureCapacity(list, mCheatListSize(list) + 1);
        if (!list->vector) return false;
        mCheatListUnshift(list, boundary, 1);
        list->vector[boundary] = (struct mCheat){ .type = CHEAT_ASSIGN, .width = 1, .repeat = 0 };
        ++list->vector[i].repeat;
    }
    return true;
}

// Keep mGBA's seed schedule and instruction parser. Decode a CB word as a
// 48-bit unsigned value so its top byte never undergoes a signed left shift.
// The CB permutation numbers bits from the first byte, LSB first.
static unsigned ga_cb_bit(unsigned index) {
    return (5u - index / 8) * 8 + index % 8;
}

struct ga_cb_block {
    uint32_t address;
    unsigned left;
};

static bool ga_cb_word(struct GBACheatSet* s, uint32_t a, uint16_t b, struct ga_cb_block* block) {
    const uint32_t master = s->cbMaster;
    if (master) {
        uint64_t word = ((uint64_t)a << 16) | b;
        for (unsigned i = 48; i--;) {
            if (s->cbTable[i] >= 48) return false;
            unsigned x = ga_cb_bit(i), y = ga_cb_bit(s->cbTable[i]);
            uint64_t delta = ((word >> x) ^ (word >> y)) & 1u;
            word ^= (delta << x) ^ (delta << y);
        }
        const uint64_t lanes = 0x010101010101ULL;
        word ^= ((uint64_t)s->cbSeeds[0] << 16) | (uint16_t)s->cbSeeds[1];
        word ^= ((word << 8) & 0xffffffffffffULL) ^ (lanes * ((master >> 8) & 255u));
        word ^= (word >> 8) ^ (lanes * (master & 255u));
        a = (uint32_t)(word >> 16) ^ s->cbSeeds[2];
        b = (uint16_t)(word ^ s->cbSeeds[3]);
    }
    // CB 5 counts pairs of bytes. The following decrypted lines are data,
    // even if their high nibble looks like a hook, seed or another action.
    if (block->left) {
        const uint64_t bytes = ((uint64_t)a << 16) | b;
        for (int shift = 40; shift >= 0; shift -= 8) {
            const uint8_t v = (uint8_t)(bytes >> shift);
            if (!block->left) {
                if (v) return false; // only zero padding in the last partial line
                continue;
            }
            *mCheatListAppend(&s->d.list) = (struct mCheat){ .type = CHEAT_ASSIGN,
                .width = 1, .address = block->address++, .operand = v, .repeat = 1 };
            --block->left;
        }
        return true;
    }
    if (s->incompleteCheat == COMPLETE) {
        unsigned type = a >> 28;
        if (type == CB_ENCRYPT)
            return !master && !mCheatListSize(&s->d.list) && GBACheatAddCodeBreaker(s, a, b);
        if (type == CB_GAME_ID || type == CB_HOOK) return false;
        if (type == CB_FILL_8) {
            block->address = a & 0x0FFFFFFFu;
            block->left = 2u * b;
            if (!b || block->left > GA_ACTION_WRITES ||
                !ga_work_range(block->address, (uint64_t)block->address + block->left)) return false;
            // A CB comparison guards one action, including all its payload.
            size_t n = mCheatListSize(&s->d.list);
            if (n && s->d.list.vector[n-1].type >= CHEAT_IF_EQ) {
                struct mCheat* guard = &s->d.list.vector[n-1];
                // ga_action_safe validates the single read (WRAM or KEYINPUT)
                // independently from the complete destination byte range.
                guard->repeat = block->left;
            }
            return true;
        }
    }
    s->cbMaster = 0; // Already decoded, including the second word of a slide.
    bool ok = GBACheatAddCodeBreaker(s, a, b);
    s->cbMaster = master;
    return ok;
}

static bool ga_action_line(struct GBACheatSet* s, unsigned fmt, const char* p, size_t len, bool rejectRaw,
                           struct ga_cb_block* block) {
    if (len != (fmt == GA_GBA_CB ? 13u : 17u) || p[8] != ' ') return false;
    uint32_t a = 0, b = 0;
    for (size_t i = 0; i < len; ++i) {
        if (i == 8) continue;
        int value = hexval(p[i]);
        if (value < 0) return false;
        if (i < 8) a = (a << 4) | (unsigned)value;
        else b = (b << 4) | (unsigned)value;
    }
    // A leading RAM address could mean RAW word or GS byte. Let the user
    // choose explicitly even if just one value happens to fit that byte.
    if (rejectRaw && ga_work_range(a, (uint64_t)a + 1)) return false;
    if (fmt == GA_GBA_CB) return ga_cb_word(s, a, (uint16_t)b, block);
    if (fmt == GA_GBA_GS_V12 || fmt == GA_GBA_AR_V3)
        GBACheatDecryptGameShark(&a, &b, s->gsaSeeds);
    if (fmt == GA_GBA_GS_V12 || fmt == GA_GBA_GS_V12_RAW) {
        if (s->incompleteCheat != COMPLETE) {
            if (s->remainingAddresses < 1 || (s->remainingAddresses == 1 && b)) return false;
            return GBACheatAddGameSharkRaw(s, a, b);
        }
        switch (a >> 28) {
        case GSA_ASSIGN_LIST: {
            // mGBA counts the value itself as the first target. Never drop
            // that write or accept a literal outside aligned work RAM.
            unsigned count = a & 0xFFFFu;
            if ((a >> 16) != 0x3000u || count < 2 || count > 2 * GA_ACTION_LINES - 1 ||
                b % 4 || !ga_work_range(b, (uint64_t)b + 4)) return false;
            // mCheatRefresh counts decoded operations. A false E-range may
            // skip the whole group, never only a prefix of its targets.
            size_t n = mCheatListSize(&s->d.list);
            for (size_t i = 0; i < n; ++i) {
                const struct mCheat* op = &s->d.list.vector[i];
                if (op->type != CHEAT_IF_EQ) continue;
                size_t skip = i + 1 + op->repeat;
                if (skip > n && skip < n + count) return false;
            }
            return GBACheatAddGameSharkRaw(s, a, b);
        }
        case GSA_ASSIGN_1: case GSA_ASSIGN_2: case GSA_ASSIGN_4:
        case GSA_IF_EQ: case GSA_IF_EQ_RANGE:
            return GBACheatAddGameSharkRaw(s, a, b);
        default:
            return false;
        }
    }
    if (s->incompleteCheat == COMPLETE) {
        if (!a) {
            switch (b & 0xff000000u) {
            case PAR3_OTHER_ENDIF: case PAR3_OTHER_ELSE: {
                // An open V3 block stores the IF length in repeat at ELSE.
                // Count decoded actions so seeds and blank lines cannot fill a branch.
                const size_t n = mCheatListSize(&s->d.list);
                if (s->currentBlock >= n) return false;
                const size_t thenLength = s->d.list.vector[s->currentBlock].repeat;
                if (thenLength && (b & 0xff000000u) == PAR3_OTHER_ELSE) return false;
                const size_t first = s->currentBlock + 1 + thenLength;
                if (first >= n) return false;
                // NEXT and NEXT_TWO must not consume actions beyond this branch.
                for (size_t i = first; i < n; ++i) {
                    const struct mCheat* op = &s->d.list.vector[i];
                    if (op->type >= CHEAT_IF_EQ && op->repeat > n - i - 1) return false;
                }
                break;
            }
            case PAR3_OTHER_FILL_1: case PAR3_OTHER_FILL_2: case PAR3_OTHER_FILL_4:
                break;
            default:
                return false;
            }
        } else if (a != 0xDEADFACEu) {
            // mGBA implicitly ends the preceding block when another opens.
            if ((a & PAR3_COND) && (a & PAR3_ACTION) == PAR3_ACTION_BLOCK && s->currentBlock != COMPLETE) return false;
            // Reject reserved widths before the upstream decoder computes a shift.
            if ((a & PAR3_WIDTH) == PAR3_WIDTH_FALSE || b == 0x001DC0DEu ||
                (a & 0x01000000u) || (a >> 24) == 0xC4u) return false;
            if (!(a & PAR3_COND) && (a & PAR3_BASE) != PAR3_BASE_ASSIGN &&
                (a & PAR3_BASE) != PAR3_BASE_ADD) return false;
        }
    }
    return GBACheatAddProActionReplayRaw(s, a, b);
}

static struct mCheatSet* ga_try_actions(struct mCheatDevice* dev, const char* code, unsigned fmt, bool rejectRaw) {
    struct GBACheatSet* s = (struct GBACheatSet*)dev->createSet(dev, NULL);
    if (!s) return NULL;
    if (fmt == GA_GBA_GS_V12 || fmt == GA_GBA_AR_V3)
        GBACheatSetGameSharkVersion(s, fmt == GA_GBA_GS_V12 ? GBA_GS_GSAV1 : GBA_GS_PARV3);
    // CB block data emits up to six byte stores per line, GS groups two
    // words. Reserve first: mGBA retains a pointer while appending a pair.
    unsigned bound = 1;
    for (const char* p = code; *p && bound < GA_ACTION_LINES; ++p) if (*p == '\n') ++bound;
    if (fmt == GA_GBA_CB) bound *= 6;
    else if (fmt == GA_GBA_GS_V12 || fmt == GA_GBA_GS_V12_RAW) bound *= 2;
    mCheatListEnsureCapacity(&s->d.list, bound);
    if (!s->d.list.vector) goto fail;
    memset(s->d.list.vector, 0, bound * sizeof(struct mCheat));
    struct ga_cb_block block = {0};
    unsigned lines = 0;
    for (const char* p = code; *p;) {
        const char* q = strchr(p, '\n');
        size_t n = q ? (size_t)(q - p) : strlen(p);
        while (n && (p[n-1] == '\r' || p[n-1] == ' ')) --n;
        while (n && *p == ' ') { ++p; --n; }
        if (n && (++lines > GA_ACTION_LINES || !ga_action_line(s, fmt, p, n, rejectRaw && lines == 1, &block))) goto fail;
        if (!q) break;
        p = q + 1;
    }
    if (block.left) goto fail;
    if ((fmt == GA_GBA_AR_V3 || fmt == GA_GBA_AR_V3_RAW) && !ga_word_ops(&s->d.list)) goto fail;
    if (ga_action_safe(s) && ga_close_branches(&s->d.list)) return &s->d;
fail:
    mCheatSetDeinit(&s->d);
    return NULL;
}

static struct mCheatSet* ga_gba_actions(struct mCheatDevice* dev, const char* code, unsigned fmt) {
    if (!code || strnlen(code, 4097) > 4096 || fmt < GA_GBA_CB || fmt > GA_GBA_V3) return NULL;
    if (fmt <= GA_GBA_AR_V3_RAW) return ga_try_actions(dev, code, fmt, false);
    unsigned first = fmt == GA_GBA_V3 ? GA_GBA_AR_V3 : GA_GBA_GS_V12;
    unsigned last = fmt == GA_GBA_V12 ? GA_GBA_GS_V12_RAW : GA_GBA_AR_V3_RAW;
    struct mCheatSet* found = NULL;
    for (unsigned f = first; f <= last; ++f) {
        struct mCheatSet* set = ga_try_actions(dev, code, f, fmt == GA_GBA_AUTO);
        if (!set) continue;
        // Picking the first plausible decoder can write to the wrong address.
        if (found) {
            mCheatSetDeinit(set);
            mCheatSetDeinit(found);
            return NULL;
        }
        found = set;
    }
    return found;
}

#endif
