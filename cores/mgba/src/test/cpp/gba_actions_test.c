/* SPDX-License-Identifier: GPL-3.0-only
 * A synthetic GBA memory bus for the actual mGBA 0.10.5 parser and executor.
 * The detached set must never ask for a ROM hook. */
#include "../../main/cpp/gba_actions.h"
#include <mgba/core/core.h>
#include <mgba/internal/gba/gba.h>
#include <assert.h>
#include <stdio.h>

const struct mCoreMemoryBlock* mCoreGetMemoryBlockInfo(struct mCore* core, uint32_t address) {
    (void)core; (void)address;
    abort();
}
void GBASetBreakpoint(struct GBA* gba, struct mCPUComponent* c, uint32_t addr, enum ExecutionMode mode, uint32_t* opcode) {
    (void)gba; (void)c; (void)addr; (void)mode; (void)opcode;
    abort();
}
void GBAClearBreakpoint(struct GBA* gba, uint32_t addr, enum ExecutionMode mode, uint32_t opcode) {
    (void)gba; (void)addr; (void)mode; (void)opcode;
    abort();
}

static uint8_t mem[0x40000];
static uint16_t keys;
static uint32_t read8(struct mCore* c, uint32_t a) {
    (void)c;
    assert(a >= 0x02000000 && a < 0x02040000);
    return mem[a - 0x02000000];
}
static void write8(struct mCore* c, uint32_t a, uint8_t v) {
    (void)c;
    assert(a >= 0x02000000 && a < 0x02040000);
    mem[a - 0x02000000] = v;
}
static void write16(struct mCore* c, uint32_t a, uint16_t v) {
    assert(!(a % 2));
    write8(c, a, v); write8(c, a+1, v>>8);
}
static void write32(struct mCore* c, uint32_t a, uint32_t v) {
    assert(!(a % 4));
    write16(c, a, v); write16(c, a+2, v>>16);
}
static uint32_t read16(struct mCore* c, uint32_t a) {
    (void)c;
    if (a == 0x04000130) return keys;
    assert(a >= 0x02000000 && a < 0x0203ffff);
    return mem[a - 0x02000000] | (mem[a - 0x02000000 + 1] << 8);
}
static uint32_t read32(struct mCore* c, uint32_t a) {
    return read16(c, a) | (read16(c, a+2) << 16);
}
static void run(struct mCheatDevice* d, unsigned fmt, const char* lines) {
    struct mCheatSet* s = ga_gba_actions(d, lines, fmt);
    assert(s && !mCheatSetsSize(&d->cheats));
    mCheatAddSet(d, s);
    mCheatRefresh(d, s);
    mCheatRemoveSet(d, s);
    mCheatSetDeinit(s);
}

static void signed_conditions(struct mCheatDevice* d) {
    // The byte loaded by the first code is -1. A signed comparison must
    // see that write in this frame, even when the entry is encrypted.
    const unsigned modes[] = { GA_GBA_AR_V3, GA_GBA_V3, GA_GBA_AUTO };
    for (unsigned i=0;i<3;++i) {
        mem[0x120] = 9;
        mem[0x140] = 0;
        run(d, modes[i], "205F2FC2 7AC94D02\n64970922 1413EC4F\nA5D74139 744D53CF");
        assert(mem[0x120] == 0xFF && mem[0x140] == 0x11);
    }
    const int pairs[][2] = { {-128,1}, {1,-128}, {-2,-1}, {-1,-2}, {0,1}, {1,0}, {-1,-1} };
    for (unsigned half=0;half<2;++half) {
        const unsigned mask = half ? 0xFFFF : 0xFF;
        const unsigned width = half ? PAR3_WIDTH_2 : PAR3_WIDTH_1;
        for (size_t i=0;i<sizeof(pairs)/sizeof(*pairs);++i) {
            const int lhs=pairs[i][0], rhs=pairs[i][1];
            const unsigned a=lhs & mask, b=rhs & mask;
            write16(d->p, 0x02000124, a);
            memset(mem+0x140,0,8);
            char program[512];
            // LT next two includes an expanded word add. GT guards an IF/ELSE.
            // The unsigned controls must still compare unsigned in both widths.
            snprintf(program,sizeof(program),
                "%08X %08X\n00200140 00000011\n84200144 00000001\n"
                "%08X %08X\n00200141 00000022\n00000000 60000000\n00200141 00000033\n00000000 40000000\n"
                "%08X %08X\n00200142 00000044\n%08X %08X\n00200143 00000055",
                0x58200124u | width,b,0xA0200124u | width,b,0x28200124u | width,b,0x30200124u | width,b);
            run(d, GA_GBA_AR_V3_RAW, program);
            assert(mem[0x140] == (lhs < rhs ? 0x11 : 0));
            assert(read32(d->p,0x02000144) == (unsigned)(lhs < rhs));
            assert(mem[0x141] == (lhs > rhs ? 0x22 : 0x33));
            assert(mem[0x142] == (a < b ? 0x44 : 0));
            assert(mem[0x143] == (a > b ? 0x55 : 0));
        }
    }
}

static void guarded_gs_lists(struct mCheatDevice* d) {
    // GS E counts decoded writes, including the first target in the list header.
    // In both cases the last word is independent of the two guarded targets.
    const char* code[] = {
        "E002BEEF 02000124\n30000002 020013F0\n02000050 00000000\n22000128 12345678",
        "E8A31729 9B8FBD5C\n5090B498 8C245DAB\n1D1B1FA4 6C0CBAC9\n5CD47C86 7B9447B2",
    };
    for (unsigned i = 0; i < 2; ++i) {
        const unsigned modes[] = { i ? GA_GBA_GS_V12 : GA_GBA_GS_V12_RAW, GA_GBA_V12, GA_GBA_AUTO };
        for (unsigned j = 0; j < 3; ++j) {
            for (unsigned pass = 0; pass < 2; ++pass) {
                write16(d->p, 0x02000124, pass ? 0xBEEF : 0);
                write32(d->p, 0x020013F0, 0);
                write32(d->p, 0x02000050, 0);
                write32(d->p, 0x02000128, 0);
                run(d, modes[j], code[i]);
                assert(read32(d->p, 0x020013F0) == (pass ? 0x020013F0 : 0));
                assert(read32(d->p, 0x02000050) == (pass ? 0x020013F0 : 0));
                assert(read32(d->p, 0x02000128) == 0x12345678);
            }
        }
    }
    // A prior write consumes one slot. Three more are needed for the full list.
    const char* multi = "E00403FE 04000130\n12000100 000000AA\n30000003 020013F0\n"
                        "02000020 02000040\n22000128 12345678";
    for (unsigned pass = 0; pass < 2; ++pass) {
        keys = pass ? 0x03FE : 0x03FF;
        write16(d->p, 0x02000100, 0);
        const uint32_t targets[] = { 0x020013F0, 0x02000020, 0x02000040 };
        for (unsigned k = 0; k < 3; ++k) write32(d->p, targets[k], 0);
        write32(d->p, 0x02000128, 0);
        run(d, GA_GBA_GS_V12_RAW, multi);
        assert(read16(d->p, 0x02000100) == (pass ? 0xAA : 0));
        for (unsigned k = 0; k < 3; ++k)
            assert(read32(d->p, targets[k]) == (pass ? 0x020013F0 : 0));
        assert(read32(d->p, 0x02000128) == 0x12345678);
    }
    const char* invalid[] = {
        "E001BEEF 02000124\n30000002 020013F0\n02000050 00000000", // skips header only
        "E003BEEF 02000124\n12000100 000000AA\n30000003 020013F0\n02000020 02000040", // splits list
        "E003BEEF 02000124\n30000002 020013F0\n02000050 00000000", // skip past end
        "E002BEEF 02000124\n30000002 020013F0\n0E000050 00000000", // save address
        "E002BEEF 02000124\n30000002 020013F0", // missing payload
    };
    for (size_t i = 0; i < sizeof(invalid)/sizeof(*invalid); ++i)
        assert(!ga_gba_actions(d, invalid[i], GA_GBA_GS_V12_RAW));
    assert(!ga_gba_actions(d, "64E57DB8 E58612CE\n5090B498 8C245DAB\n1D1B1FA4 6C0CBAC9", GA_GBA_GS_V12));
}

int main(void) {
    struct mCore core = { .busWrite8 = write8, .busWrite16 = write16, .busWrite32 = write32,
        .busRead8 = read8, .busRead16 = read16, .busRead32 = read32 };
    struct mCheatDevice* d = GBACheatDeviceCreate();
    d->p = &core;
    struct mCheatSet* raw = d->createSet(d, NULL);
    assert(ga_raw_line(raw, "0202595E:03E7"));
    memset(mem + 0x20, 0x55, 10);
    assert(ga_raw_line(raw, "02000021:ABCD"));
    assert(ga_raw_line(raw, "02000023:1234BEEF"));
    assert(ga_raw_line(raw, "02000028:77"));
    assert(!ga_raw_line(raw, "0203FFFD:11223344"));
    assert(!ga_raw_line(raw, "03007FFF:1122"));
    assert(!ga_raw_line(raw, "04000130:1111"));
    assert(!ga_raw_line(raw, "08000000:1111"));
    mCheatRefresh(d, raw);
    mCheatSetDeinit(raw);
    assert(read16(&core,0x0202595E) == 999);
    const uint8_t expected[] = { 0x55, 0xCD, 0xAB, 0xEF, 0xBE, 0x34, 0x12, 0x55, 0x77, 0x55 };
    assert(!memcmp(mem + 0x20, expected, sizeof(expected)));
    write32(&core, 0x02000010, 0xffffffff);
    run(d, GA_GBA_AUTO, "22000010 00000063");
    assert(mem[16] == 99 && mem[17] == 0 && mem[18] == 0 && mem[19] == 0);
    write32(&core, 0x02000010, 0xffffffff);
    assert(!ga_gba_actions(d, "02000010 00000063", GA_GBA_AUTO));
    run(d, GA_GBA_GS_V12_RAW, "02000010 00000063");
    assert(mem[16] == 99 && mem[17] == 255 && mem[18] == 255 && mem[19] == 255);
    run(d, GA_GBA_CB, "32025486 0064\n42000100 0010\n00010003 0008");
    assert(mem[0x25486] == 100 && mem[0x100] == 16 && mem[0x108] == 17 && mem[0x110] == 18);
    run(d, GA_GBA_CB, "72000100 0010\n82000104 BEEF\n72000100 0020\n82000104 BAD0");
    assert(read16(&core,0x02000104) == 0xBEEF);
    run(d, GA_GBA_CB, "22000100 0008\n62000100 001F\nE2000100 0002");
    assert(mem[0x100] == 26);
    keys = 1;
    run(d, GA_GBA_CB, "D0000020 0001\n32000100 00A5");
    assert(mem[0x100] == 26);
    keys = 0;
    run(d, GA_GBA_CB, "D0000020 0001\n32000100 00A5");
    assert(mem[0x100] == 0xA5);
    const unsigned formats[] = { GA_GBA_GS_V12_RAW, GA_GBA_GS_V12, GA_GBA_AR_V3_RAW, GA_GBA_AR_V3 };
    const char* codes[] = {
        "22002758 0098967F", "43672D3B 9656ADF0",
        "04202758 0098967F", "C573BD97 D19015C3"
    };
    for (unsigned i=0;i<4;++i) {
        unsigned modes[] = { formats[i], GA_GBA_AUTO, i < 2 ? GA_GBA_V12 : GA_GBA_V3 };
        for (unsigned j=0;j<3;++j) {
            write32(&core, 0x02002758, 0);
            run(d, modes[j], codes[i]);
            assert(read16(&core, 0x02002758) == 0x967F && read16(&core, 0x0200275A) == 0x98);
        }
    }
    run(d, GA_GBA_GS_V12_RAW, "12000100 0000A5A5\r\nD2000100 0000A5A5\n02000102 00000033");
    assert(mem[0x102] == 0x33);
    run(d, GA_GBA_AR_V3_RAW, "02200100 00020044\n0A200100 00000044\n00200101 00000055");
    assert(mem[0x100] == 0x44 && mem[0x101] == 0x55 && mem[0x102] == 0x44 && mem[0x104] == 0x44);
    // CB 7 must guard the entire 4 slide including its continuation, not the next 3.
    const char* cbKeys = "74000130 03FE\n42000110 0012\n00020003 0004\n3200011C 00A1";
    memset(mem + 0x110, 0, 16);
    keys = 0x3ff;
    run(d, GA_GBA_CB, cbKeys);
    assert(!mem[0x110] && !mem[0x118] && mem[0x11C] == 0xA1);
    keys = 0x3fe;
    run(d, GA_GBA_CB, cbKeys);
    assert(mem[0x110] == 0x12 && mem[0x114] == 0x14 && mem[0x118] == 0x16);
    // One comparison covers every byte of CB 5. The following CB 3 runs
    // independently. Data can itself resemble an action or encryption seed.
    const char* blockCode = "72000230 0001\n52000201 0004\n91234567 89AB\nCDEF0000 0000\n32000210 00CC";
    const char* encryptedBlock = "9A561234 ABFF\n7A12C088 05B6\nFADE40B0 A636\n847F1E36 39ED\n1C660C06 14F0\n95F596CD EE29";
    const uint8_t bytes[] = { 0x55, 0x91, 0x23, 0x45, 0x67, 0x89, 0xAB, 0xCD, 0xEF, 0x55 };
    for (unsigned i = 0; i < 2; ++i) {
        const char* text = i ? encryptedBlock : blockCode;
        memset(mem + 0x200, 0x55, 17);
        write16(&core, 0x02000230, 0);
        run(d, GA_GBA_CB, text);
        for (unsigned j = 0; j < 16; ++j) assert(mem[0x200 + j] == 0x55);
        assert(mem[0x210] == 0xCC);
        write16(&core, 0x02000230, 1);
        run(d, GA_GBA_CB, text);
        assert(!memcmp(mem + 0x200, bytes, sizeof(bytes)));
    }
    run(d, GA_GBA_CB, "5203FFFC 0002\n0102A0B0 0000");
    assert(read32(&core, 0x0203FFFC) == 0xB0A00201);
    const char* cbKeyBlocks[] = {
        "74000130 03FE\n52000250 0004\n01020304 0506\n07080000 0000\n32000258 00AA",
        "D0000020 0001\n52000250 0004\n01020304 0506\n07080000 0000\n32000258 00AA"
    };
    for (unsigned i = 0; i < 2; ++i) {
        memset(mem + 0x250, 0, 9);
        keys = 0x3ff;
        run(d, GA_GBA_CB, cbKeyBlocks[i]);
        assert(!read32(&core,0x02000250) && !read32(&core,0x02000254) && mem[0x258] == 0xAA);
        keys = 0x3fe;
        run(d, GA_GBA_CB, cbKeyBlocks[i]);
        assert(!memcmp(mem+0x250, "\x01\x02\x03\x04\x05\x06\x07\x08\xAA", 9));
    }
    // A slide continuation has priority over its first nibble.
    run(d, GA_GBA_CB, "72000230 0001\n42000240 FFFE\n50000002 0002\n32000244 0077");
    assert(read32(&core, 0x02000240) == 0x4FFEFFFE && mem[0x244] == 0x77);
    // Check each possible low-byte seed for a complete 48-bit permutation.
    struct GBACheatSet* cb = (struct GBACheatSet*)d->createSet(d, NULL);
    struct ga_cb_block block = {0};
    for (unsigned seed = 0; seed < 256; ++seed) {
        cb->cbMaster = 0;
        assert(ga_cb_word(cb, 0x9A561234, 0xAB00 | seed, &block));
        uint64_t seen = 0;
        for (size_t j = 0; j < sizeof(cb->cbTable); ++j) {
            assert(cb->cbTable[j] < 48);
            seen |= 1ULL << cb->cbTable[j];
        }
        assert(seen == 0xffffffffffffULL);
    }
    mCheatSetDeinit(&cb->d);
    // Synthetic CB 9 stream: 3 byte, 7 guard, 4 slide, 8 halfword, key + 3.
    // The ciphertext's high nibble cannot be used to classify the command.
    const char* seeded = "9A561234 ABFF\nDAE49B0E E379\n391A4030 04F6\nB5DFC179 E066\n"
        "BBE64802 B652\nC66FBA2A F30B\n7A1A20F5 05A4\n95D1D649 2C6F";
    write16(&core, 0x02000120, 1);
    keys = 0x3ff;
    run(d, GA_GBA_CB, seeded);
    assert(mem[0x160] == 0x7D && !mem[0x164] && !mem[0x16C]);
    assert(read16(&core, 0x02000170) == 0xBEEF && !mem[0x174]);
    write16(&core, 0x02000120, 0);
    keys = 0x3fe;
    run(d, GA_GBA_CB, seeded);
    assert(mem[0x164] == 0xF0 && mem[0x168] == 0xF1 && mem[0x16C] == 0xF2 && mem[0x174] == 0x88);
    const char* gs[] = {
        "D4000130 000003FE\n12000124 0000BEEF\nE002BEEF 02000124\n22000128 12345678\n0200012C 00000044",
        "E8E71EAC 9593C0BD\n560B2E11 39FF00AB\nE8A31729 9B8FBD5C\n5CD47C86 7B9447B2\n733037DC D3BBAAD3"
    };
    const char* ar[] = {
        "0A400130 000003FE\n84200120 00000001\n00000000 84200140\n7FFFFFFF 01030001",
        "29FB5436 E55AE3F0\nB25B568D BD0B368A\nF9B8E395 88EA34C0\nA0B2FFC0 3CA669FD"
    };
    for (unsigned i = 0; i < 2; ++i) {
        const unsigned gsModes[] = { i ? GA_GBA_GS_V12 : GA_GBA_GS_V12_RAW, GA_GBA_V12, GA_GBA_AUTO };
        const unsigned arModes[] = { i ? GA_GBA_AR_V3 : GA_GBA_AR_V3_RAW, GA_GBA_V3, GA_GBA_AUTO };
        for (unsigned j = 0; j < 3; ++j) {
            memset(mem + 0x120, 0, 0x30);
            write32(&core, 0x02000120, 0x7FFFFFFF);
            keys = 0x3ff;
            run(d, gsModes[j], gs[i]);
            run(d, arModes[j], ar[i]);
            assert(!mem[0x124] && !mem[0x128] && !mem[0x12C]);
            assert(read32(&core, 0x02000120) == 0x7FFFFFFF);
            assert(read32(&core, 0x02000140) == 0x7FFFFFFF && read32(&core, 0x02000148) == 0x80000001);
            keys = 0x3fe;
            run(d, gsModes[j], gs[i]);
            run(d, arModes[j], ar[i]);
            assert(read16(&core, 0x02000124) == 0xBEEF && read32(&core, 0x02000128) == 0x12345678 && mem[0x12C] == 0x44);
            assert(read32(&core, 0x02000120) == 0x80000000);
        }
    }
    const char* branch = "8A200124 0000BEEF\n84200120 00000001\n00000000 60000000\n84200120 FFFFFFFF\n00000000 40000000";
    write32(&core, 0x02000120, 0xffffffff);
    run(d, GA_GBA_AR_V3_RAW, branch);
    assert(!read32(&core, 0x02000120));
    mem[0x124] = 0;
    run(d, GA_GBA_AR_V3_RAW, branch);
    assert(read32(&core, 0x02000120) == 0xffffffff);
    // Two adjacent V3 blocks, each with its own explicit ENDIF and no ELSE.
    write16(&core, 0x02000124, 0xBE00);
    run(d, GA_GBA_AR_V3_RAW, "8A200124 0000BEEF\n00200130 00000011\n00000000 40000000\n"
        "8A200124 0000BE00\n00200131 00000022\n00000000 40000000");
    assert(!mem[0x130] && mem[0x131] == 0x22);
    // NEXT_TWO covers the slide and the byte write. The slide data looks like a nested block.
    run(d, GA_GBA_AR_V3_RAW, "8A200124 0000BE00\n4A200124 0000BE00\n00000000 84200138\n"
        "8A200124 00010001\n00200132 00000033\n00000000 40000000");
    assert(read32(&core, 0x02000138) == 0x8A200124 && mem[0x132] == 0x33);
    // Encrypted IF, byte write, ELSE, byte write, ENDIF.
    run(d, GA_GBA_AR_V3, "1E717308 9B42DCB9\n788ABF89 E22C6FAA\n00099EEC 7CE361A4\n"
        "A1FA7520 5C8155AB\n1E27D83B BBFB6923");
    assert(mem[0x130] == 0x22);
    const char* badBranches[] = {
        "8A200124 0000BEEF\n00000000 60000000\n00200130 00000011\n00000000 40000000", // empty IF
        "8A200124 0000BEEF\n00200130 00000011\n00000000 60000000\n00000000 40000000", // empty ELSE
        ("8A200124 0000BEEF\n00200130 00000011\n00000000 60000000\n00200130 00000022\n"
            "00000000 60000000\n00200130 00000033\n00000000 40000000"), // second ELSE
        "8A200124 0000BEEF\n00200130 00000011", // missing ENDIF
        "8A200124 0000BEEF\n00200130 00000011\n8A200124 0000BE00\n00200131 00000022\n00000000 40000000",
        "8A200124 0000BEEF\n0A200124 0000BE00\n00000000 40000000\n00200130 00000011", // guard escapes IF
        "8A200124 0000BEEF\n4A200124 0000BE00\n00200130 00000022\n00000000 40000000\n00200130 00000011",
        "8A200124 0000BEEF\nDEADFACE 00000000\n00000000 60000000\n00200130 00000022\n00000000 40000000",
        "8A200124 0000BEEF\n00000000 40000000\n00200130 00000011",
        "00200130 00000011\n00000000 60000000",
        "00200130 00000011\n00000000 40000000",
    };
    for (size_t i=0;i<sizeof(badBranches)/sizeof(*badBranches);++i) {
        assert(!ga_gba_actions(d, badBranches[i], GA_GBA_AR_V3_RAW));
        assert(!ga_gba_actions(d, badBranches[i], GA_GBA_V3));
        assert(!ga_gba_actions(d, badBranches[i], GA_GBA_AUTO));
    }
    assert(!ga_gba_actions(d, "1E717308 9B42DCB9\n00099EEC 7CE361A4\nA1FA7520 5C8155AB\n"
        "1E27D83B BBFB6923", GA_GBA_AR_V3));
    assert(mem[0x130] == 0x22 && !mCheatSetsSize(&d->cheats));
    // A skipped final NEXT or NEXT_TWO must not fall through into ELSE.
    const char* guarded =
        "8A200124 0000BE00\n0A200126 00000001\n00200180 00000011\n"
        "00000000 60000000\n00200180 00000022\n00000000 40000000\n"
        "8A200124 0000BE00\n4A200126 00000001\n00200181 00000033\n84200184 00000001\n"
        "00000000 60000000\n00200181 00000044\n00000000 40000000\n00200182 00000055";
    for (unsigned mode = 0; mode < 4; ++mode) {
        memset(mem+0x180, 0, 8);
        write16(&core, 0x02000124, mode & 1 ? 0xbe00 : 0xbeef);
        write16(&core, 0x02000126, mode >> 1);
        run(d, GA_GBA_AR_V3_RAW, guarded);
        assert(mem[0x180] == (!(mode&1) ? 0x22 : mode==3 ? 0x11 : 0));
        assert(mem[0x181] == (!(mode&1) ? 0x44 : mode==3 ? 0x33 : 0));
        assert(mem[0x182] == 0x55 && read32(&core, 0x02000184) == (mode==3));
    }
    const char* bad[] = {
        "52000200 0000", "52000200 0004\n11223344 5566", "52000200 0001\n11223344 5566",
        "5203FFFD 0002\n11223344 0000", "53007FFF 0001\n11220000 0000", "52000200 FFFF",
        "54000130 0001\n01020000 0000", "58000000 0001\n01020000 0000",
        "74000132 0000\n52000200 0001\n01020000 0000", // Only KEYINPUT is a valid I/O guard.
        "9A561234 ABFF", "32000100 0012\n9A561234 ABFF", "9A561234 ABFF\nB5DFC179 E066",
        "9A561234 ABFF\n9F4BD489 2D9C\n29266882 84B2", // slide extends beyond EWRAM
        "9A561234 ABFF\nDAE49B0E E379\n392E4832 84F2", // hook
        "9A561234 ABFF\nDAE49B0E E379\n7A0C28B6 85BD", // ROM
        "9A561234 ABFF\nDAE49B0E E379\nA982C80A 1456", // I/O
        "9A561234 ABFF\nDAE49B0E E379\n392E68F3 84A2", // second seed
        "", "42000000 0001", "72000000 0001", "32000000 1000", "8203FFFF 0001",
        "4203FFFE 0001\n00000002 0002", "42000000 0001\n00000401 0002",
        "42000000 0001\n00000000 0002", "32000100 0022\n34000130 AAAA",
        "12000000 0001", "0202595E 03E7", "38000000 0001", "33008000 0020", "32000000 01X2",
    };
    for (size_t i=0;i<sizeof(bad)/sizeof(*bad);++i) assert(!ga_gba_actions(d,bad[i],GA_GBA_CB));
    assert(!ga_gba_actions(d,"06200000 00000001",GA_GBA_AR_V3_RAW));
    assert(!ga_gba_actions(d,"44200000 00000001",GA_GBA_AR_V3_RAW));
    assert(!ga_gba_actions(d,"84200002 00000001",GA_GBA_AR_V3_RAW));
    assert(!ga_gba_actions(d,"84400130 00000001",GA_GBA_AR_V3_RAW));
    assert(!ga_gba_actions(d,"00000000 8423FFFC\n00000001 01020001",GA_GBA_AR_V3_RAW));
    assert(!ga_gba_actions(d,"74000132 0001\n32000100 0001",GA_GBA_CB));
    assert(!ga_gba_actions(d,"84000130 0001",GA_GBA_CB));
    assert(!ga_gba_actions(d,"14000130 00000001",GA_GBA_GS_V12_RAW));
    assert(!ga_gba_actions(d,"60000000 00000001",GA_GBA_GS_V12_RAW));
    // ASSERTION-CHANGE: previously rejected all GS 3 lists. mGBA counts
    // the literal as target one. All three targets must be written, not
    // just the two explicit addresses. Reject each invalid variant below.
    const char* groups[] = {
        "30000003 020013F0\n02000020 02000040",
        "96D36A7D 641868C5\n452B9A96 BD243101",
        "30000004 020013F0\n02000020 02000040\n02000050 00000000",
        "D522BF4E EE7272D1\n452B9A96 BD243101\n1D1B1FA4 6C0CBAC9",
    };
    for (unsigned i = 0; i < 4; ++i) {
        const unsigned modes[] = { i % 2 ? GA_GBA_GS_V12 : GA_GBA_GS_V12_RAW, GA_GBA_V12, GA_GBA_AUTO };
        for (unsigned j = 0; j < 3; ++j) {
            const uint32_t addresses[] = { 0x020013F0, 0x02000020, 0x02000040, 0x02000050 };
            for (unsigned k = 0; k < 4; ++k) write32(&core, addresses[k], 0);
            run(d, modes[j], groups[i]);
            for (unsigned k = 0; k < 4; ++k)
                assert(read32(&core, addresses[k]) == (k == 3 && i < 2 ? 0 : addresses[0]));
        }
    }
    const char* badGroups[] = {
        "30000000 020013F0", "30000001 020013F0", "30010003 020013F0\n02000020 02000040",
        "30000003 080013F0\n02000020 02000040", "30000003 020013F0\n02000020 04000130",
        "30000003 020013F0\n02000022 02000040", "30000004 020013F0\n02000020 02000040",
        "30000002 020013F0\n02000020 02000040", "30000003 020013F0\n03008000 02000040",
        "D2000100 00000000\n30000003 020013F0\n02000020 02000040",
    };
    for (size_t i=0;i<sizeof(badGroups)/sizeof(*badGroups);++i)
        assert(!ga_gba_actions(d,badGroups[i],GA_GBA_GS_V12_RAW));
    assert(!ga_gba_actions(d,"43672D3B 9656ADF0",GA_GBA_GS_V12_RAW));
    assert(!ga_gba_actions(d,"187E2FEA 8363416D",GA_GBA_AR_V3));
    char many[14*129+1] = {0};
    for (int i=0;i<128;++i) strcat(many, "32000100 0044\n");
    run(d, GA_GBA_CB, many);
    strcat(many, "32000100 0077\n");
    assert(!ga_gba_actions(d,many,GA_GBA_CB));
    char group[18 * 128] = "300000FF 02002000";
    for (unsigned i = 1; i < 128; ++i)
        snprintf(group + 18*i - 1, 19, "\n%08X %08X", 0x02001FFCu + 8*i, 0x02002000u + 8*i);
    run(d, GA_GBA_GS_V12_RAW, group);
    for (unsigned i = 0; i < 255; ++i) assert(read32(&core, 0x02002000 + 4*i) == 0x02002000);
    char large[14 * 128] = "52003000 017D";
    for (unsigned i = 1; i < 128; ++i) strcat(large, "\nA1B2C3D4 E5F6");
    run(d, GA_GBA_CB, large);
    for (unsigned i = 0; i < 127; ++i)
        assert(!memcmp(mem + 0x3000 + 6*i, "\xA1\xB2\xC3\xD4\xE5\xF6", 6));
    assert(!ga_work_range(0xffffffffu, 0x100000003ULL));
    assert(ga_work_range(0x03007FFEu, 0x03008000u));
    assert(!mCheatSetsSize(&d->cheats) && mem[0x100] == 0x44);
    signed_conditions(d);
    guarded_gs_lists(d);
    mCheatDeviceDestroy(d);
    puts("mGBA action codes: actual CB/GS/AR execution, encryption, conditions, bounds and rejection passed");
    return 0;
}
