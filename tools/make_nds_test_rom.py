#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
# Copyright (C) 2026 Little Goosey contributors
"""Builds the self-made Nintendo DS test program used by the melonDS core tests (D-133).

Usage: python -I tools/make_nds_test_rom.py <out-dir> --ndk <android-ndk-dir>

Writes:
  ga-test-nds.nds          DS cartridge image (unit code 0x00), game code "ZGAT" (not in melonDS' ROM list, so the
                           core assumes a 64 kbit EEPROM save: 8 KiB).
  ga-test-nds-dsionly.nds  the same program marked DSi-only (unit code 0x03) - the core must refuse it.

The program (two tiny freestanding C programs below, compiled with the NDK clang for armv5te / armv4t and linked with
lld; no library, no SDK, no BIOS call):
  ARM9  top screen (engine A, VRAM display mode): a fixed colour gradient whose blue part follows the save counter,
        a 16 x 16 block that the D-pad moves and whose colour follows every other key (A B X Y L R START SELECT),
        and a moving one-pixel frame marker on row 0. Bottom screen (engine B): backdrop colour from the stylus
        (green = no touch; touched = red/green from the touch position, blue full).
        Save: at start it reads 8 bytes from the cartridge EEPROM through AUXSPI ("GATS" + counter); each START press
        increments the counter and writes it back (WREN, WRITE, wait for WIP = 0).
        Every frame it publishes {magic, frame, keys, counter, save-ok, block x/y, pen, touch x/y} at main RAM
        0x02200100 (read by the tests through memory_read).
  ARM7  keeps PSG channel 8 playing a square tone (~440 Hz), reads X / Y / pen from EXTKEYIN and, while the pen is
        down, the touch position from the touch-screen controller over SPI; hands them to the ARM9 at 0x02200000.

Written from public hardware register descriptions only. No Nintendo logo data (the logo area stays zero; melonDS
direct boot does not check it), no BIOS, no code or data from any game. Generated files are never committed
(tools/check_independence.py refuses .nds); the Gradle androidTest asset task runs this script.
"""
import argparse
import os
import shutil
import struct
import subprocess
import sys
import tempfile

COMMON = r"""
typedef unsigned int u32; typedef unsigned short u16; typedef unsigned char u8;
#define R32(a) (*(volatile u32*)(a))
#define R16(a) (*(volatile u16*)(a))
#define R8(a)  (*(volatile u8*)(a))
struct sh  { u32 magic, ext, tx, ty, pen, a7loops; };                               /* ARM7 -> ARM9 */
struct out { u32 magic, frame, keys, count, saveok, bx, by, pen, tx, ty, a7loops; }; /* ARM9 -> tests */
#define SH  ((volatile struct sh*)0x02200000)
#define OUT ((volatile struct out*)0x02200100)
"""

ARM9 = COMMON + r"""
__asm__(".section .text.start,\"ax\"\n.global _start\n.arm\n_start:\n ldr sp, =0x023F0000\n bl main9\n1: b 1b\n.ltorg\n");
#define VRAM ((volatile u16*)0x06800000)
#define AUXSPICNT 0x040001A0
#define AUXSPIDATA 0x040001A2
static u16 rgb(u32 r, u32 g, u32 b) { return (u16)((r & 31) | ((g & 31) << 5) | ((b & 31) << 10)); }
static u32 spi(u32 v, int hold) {
    R16(AUXSPICNT) = (u16)(0xA000 | (hold ? 0x40 : 0));
    R8(AUXSPIDATA) = (u8)v;
    while (R16(AUXSPICNT) & 0x80) {}
    return R8(AUXSPIDATA);
}
static void ee_read(u32 addr, u8* dst, int n) {
    spi(0x03, 1); spi(addr >> 8, 1); spi(addr & 0xFF, 1);
    for (int i = 0; i < n; i++) dst[i] = (u8)spi(0, i < n - 1);
}
static int ee_write(u32 addr, const u8* src, int n) {
    spi(0x06, 0);                                      /* write enable */
    spi(0x02, 1); spi(addr >> 8, 1); spi(addr & 0xFF, 1);
    for (int i = 0; i < n; i++) spi(src[i], i < n - 1);
    for (int t = 0; t < 100000; t++) {                 /* wait until the write is done (status WIP = 0) */
        spi(0x05, 1);
        u32 s = spi(0, 0);
        if (!(s & 1)) return 1;
    }
    return 0;
}
void main9(void) {
    R32(0x04000304) = 0x8203;          /* POWCNT1: LCDs, 2D engine A + B, engine A on the top screen */
    R8(0x04000240) = 0x80;             /* VRAMCNT_A: bank A enabled, LCDC */
    R32(0x04000000) = 0x00020000;      /* DISPCNT A: VRAM display mode, bank A */
    R32(0x04001000) = 0x00010000;      /* DISPCNT B: graphics mode, no layer: backdrop colour only */
    R16(0x04000204) = (u16)(R16(0x04000204) & ~0x0800); /* EXMEMCNT: cartridge slot to the ARM9 */
    u8 b[8];
    ee_read(0, b, 8);
    u32 count = (b[0] == 'G' && b[1] == 'A' && b[2] == 'T' && b[3] == 'S') ? (b[4] | (b[5] << 8) | (b[6] << 16) | ((u32)b[7] << 24)) : 0;
    u32 noise = 0x02010000u, seed = 12345u; (void)noise; (void)seed;
    u32 saveok = 0, frame = 0, bx = 120, by = 88, prev = 0, drawn = 99, row = 0, ox = 120, oy = 88;
    for (;;) {
        while (R16(0x04000006) != 192) {}     /* start of vertical blank */
        u32 k = (~R16(0x04000130)) & 0x3FF;   /* A B SELECT START RIGHT LEFT UP DOWN R L */
        k |= (SH->ext & 3) << 10;             /* X Y (ARM7 only) */
        if ((k & 0x10) && bx < 240) bx++;
        if ((k & 0x20) && bx > 0) bx--;
        if ((k & 0x40) && by > 0) by--;
        if ((k & 0x80) && by < 176) by++;
        if ((k & 0x08) && !(prev & 0x08)) {   /* START pressed: count + 1 into the cartridge save */
            count++;
            u8 w[8] = {'G', 'A', 'T', 'S', (u8)count, (u8)(count >> 8), (u8)(count >> 16), (u8)(count >> 24)};
            saveok = (u32)ee_write(0, w, 8);
        }
        prev = k;
        u32 tint = (count * 5) & 31;
        /* The background is redrawn only when the counter changes, and then 16 rows per frame: a full redraw costs the
           interpreted ARM9 (no cache, code in main RAM) about 5 frames, during which keys and OUT would not be updated. */
        if (tint != drawn) { drawn = tint; row = 0; }
        if (row < 192) {
            for (u32 y = row; y < row + 16; y++)
                for (u32 x = 0; x < 256; x++) VRAM[y * 256 + x] = rgb(x >> 3, y >> 3, tint);
            row += 16;
        }
        /* restore what the last block and marker covered */
        for (u32 y = 0; y < 16; y++)
            for (u32 x = 0; x < 16; x++) VRAM[(oy + y) * 256 + ox + x] = rgb((ox + x) >> 3, (oy + y) >> 3, tint);
        VRAM[(frame - 1) & 255] = rgb(((frame - 1) & 255) >> 3, 0, tint);
        ox = bx; oy = by;
        u16 c = rgb(((k & 1) ? 31 : 0) | ((k & 0x400) ? 16 : 0), ((k & 2) ? 31 : 0) | ((k & 0x800) ? 16 : 0),
                    4 + ((k >> 2) & 1) * 4 + ((k >> 3) & 1) * 8 + ((k >> 8) & 1) * 2 + ((k >> 9) & 1) * 16);
        for (u32 y = 0; y < 16; y++)
            for (u32 x = 0; x < 16; x++) VRAM[(by + y) * 256 + bx + x] = c;
        VRAM[frame & 255] = 0x7FFF;
        u32 pen = SH->pen, tx = SH->tx, ty = SH->ty;
        R16(0x05000400) = pen ? rgb(tx >> 7, ty >> 7, 31) : rgb(0, 10, 0); /* bottom screen backdrop */
        OUT->frame = frame; OUT->keys = k; OUT->count = count; OUT->saveok = saveok; OUT->bx = bx; OUT->by = by;
        OUT->pen = pen; OUT->tx = tx; OUT->ty = ty; OUT->a7loops = SH->a7loops; OUT->magic = 0x39544147; /* "GAT9" */
#ifdef GA_NOISE
        /* D-133 round 2 (state size / compression measurements): fill main RAM outside code, OUT and the ARM7 block
           with pseudo-random words, 32 KiB per frame (about 110 frames for 3.5 MiB), like a game that uses its RAM. */
        if (noise < 0x023E0000u) {            /* stays below the stack (top 0x023F0000) */
            for (u32 a = noise; a < noise + 0x8000u; a += 4) { seed = seed * 1664525u + 1013904223u; R32(a) = seed; }
            noise += 0x8000u;
            if (noise == 0x021F0000u) noise = 0x02240000u;
        }
#endif
        frame++;
        while (R16(0x04000006) == 192) {}
    }
}
"""

ARM7 = COMMON + r"""
__asm__(".section .text.start,\"ax\"\n.global _start\n.arm\n_start:\n ldr sp, =0x0380FD00\n bl main7\n1: b 1b\n.ltorg\n");
#define SPICNT 0x040001C0
#define SPIDATA 0x040001C2
static void spi_wait(void) { while (R16(SPICNT) & 0x80) {} }
static u32 tsc(u32 cmd) {              /* touch-screen controller: 12-bit conversion result */
    R16(SPICNT) = 0x8A01; R16(SPIDATA) = (u16)cmd; spi_wait();
    R16(SPIDATA) = 0; spi_wait(); u32 hi = R16(SPIDATA) & 0xFF;
    R16(SPICNT) = 0x8201; R16(SPIDATA) = 0; spi_wait(); u32 lo = R16(SPIDATA) & 0xFF;
    return ((hi << 8) | lo) >> 3;
}
void main7(void) {
    R16(0x04000304) = 1;               /* POWCNT2: sound on */
    R16(0x04000500) = 0x807F;          /* SOUNDCNT: master enable, volume 127 */
    R16(0x04000488) = 0xED68;          /* SOUND8TMR: ~440 Hz square */
    R32(0x04000480) = 0xE340007F;      /* SOUND8CNT: start, PSG, duty 50 %, pan centre, volume 127 */
    u32 tx = 0, ty = 0, loops = 0;
    SH->magic = 0x37544147;            /* "GAT7" */
    for (;;) {
        u16 e = R16(0x04000136);       /* EXTKEYIN: bit 0 X, 1 Y, 6 pen (0 = pressed) */
#ifdef GA_SENSORS
        /* Separate fixture, no changes to the normal cartridge. Publish the game's microphone and hinge view. */
        volatile u32* status = (volatile u32*)0x02200200;
        u32 mic = tsc(0xE0) & 4095;
        status[0] = mic;
        if (mic != 2048) status[1]++;
        if (e & 0x80) {
            status[2]++;
            R32(0x04000210) = 1u << 22;                /* accept lid-open wake IRQ */
            R8(0x04000301) = 0xC0;                     /* ARM7 HALTCNT: sleep */
            /* The core may complete instructions in the current ARM7 timeslice before sleeping. */
            while (!(R32(0x04000214) & (1u << 22))) {}
            status[3]++;
            status[4] = R32(0x04000214);
            R32(0x04000214) = 1u << 22;
        }
#endif
        u32 pen = !(e & 0x40);
        if (pen) { tx = tsc(0xD0); ty = tsc(0x90); }
        SH->ext = (~e) & 3; SH->pen = pen; SH->tx = tx; SH->ty = ty; SH->a7loops = ++loops;
    }
}
"""

LD = """ENTRY(_start)
SECTIONS {{ . = 0x{base:08X}; .text : {{ *(.text.start) *(.text*) *(.rodata*) *(.data*) *(.bss*) *(COMMON) }} /DISCARD/ : {{ *(.ARM.exidx*) *(.comment) }} }}
"""


def tool(ndk, name):
    d = os.path.join(ndk, "toolchains", "llvm", "prebuilt")
    for host in sorted(os.listdir(d)):
        for ext in ("", ".exe"):
            p = os.path.join(d, host, "bin", name + ext)
            if os.path.isfile(p):
                return p
    raise SystemExit("NDK tool not found: " + name)


def build(ndk, tmp, name, src, triple, cpu, base, defines=()):
    c = os.path.join(tmp, name + ".c")
    o = os.path.join(tmp, name + ".o")
    elf = os.path.join(tmp, name + ".elf")
    bin_ = os.path.join(tmp, name + ".bin")
    ld = os.path.join(tmp, name + ".ld")
    with open(c, "w", encoding="utf-8", newline="\n") as f:
        f.write(src)
    with open(ld, "w", encoding="utf-8", newline="\n") as f:
        f.write(LD.format(base=base))
    subprocess.run([tool(ndk, "clang"), "--target=" + triple, "-mcpu=" + cpu, "-marm", "-mfloat-abi=soft", "-O2",
                    "-ffreestanding", "-fno-builtin", "-nostdlib", "-fno-pic", "-fno-exceptions", "-fno-unwind-tables",
                    "-fno-asynchronous-unwind-tables", "-ffile-prefix-map=" + tmp + "=.", *["-D" + d for d in defines], "-c", c, "-o", o], check=True)
    subprocess.run([tool(ndk, "ld.lld"), "-T", ld, "--no-undefined", "-o", elf, o], check=True)
    subprocess.run([tool(ndk, "llvm-objcopy"), "-O", "binary", elf, bin_], check=True)
    data = open(bin_, "rb").read()
    return data + b"\0" * (-len(data) % 4)


def crc16(data):
    crc = 0xFFFF
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc


def image(arm9, arm7, unit_code):
    a9_off, a9_addr = 0x8000, 0x02000000   # past the secure area (0x4000-0x7FFF), so no secure-area handling
    a7_off = (a9_off + len(arm9) + 0xFFF) & ~0xFFF
    a7_addr = 0x037F8000                    # ARM7 WRAM
    used = a7_off + len(arm7)
    size = 0x40000                           # 256 KiB (device capacity 128 KiB << 1)
    assert used <= size
    rom = bytearray(size)
    h = bytearray(0x200)
    h[0x000:0x00C] = b"GA NDS TEST\0"
    h[0x00C:0x010] = b"ZGAT"
    h[0x010:0x012] = b"00"
    h[0x012] = unit_code
    h[0x014] = 1
    struct.pack_into("<IIII", h, 0x020, a9_off, a9_addr, a9_addr, len(arm9))
    struct.pack_into("<IIII", h, 0x030, a7_off, a7_addr, a7_addr, len(arm7))
    struct.pack_into("<II", h, 0x060, 0x00586000, 0x001808F8)   # ROM control (normal / KEY1 command timings)
    struct.pack_into("<I", h, 0x080, used)
    struct.pack_into("<I", h, 0x084, 0x4000)                    # header size
    struct.pack_into("<H", h, 0x15E, crc16(bytes(h[:0x15E])))   # header CRC16 (no logo data, no logo CRC)
    rom[0:0x200] = h
    rom[a9_off:a9_off + len(arm9)] = arm9
    rom[a7_off:a7_off + len(arm7)] = arm7
    return bytes(rom)


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--ndk", default=os.environ.get("ANDROID_NDK_HOME"))
    a = ap.parse_args()
    if not a.ndk:
        raise SystemExit("--ndk is required")
    os.makedirs(a.out, exist_ok=True)
    tmp = tempfile.mkdtemp(prefix="ga-nds-")
    try:
        arm9 = build(a.ndk, tmp, "arm9", ARM9, "armv5te-none-eabi", "arm946e-s", 0x02000000)
        arm7 = build(a.ndk, tmp, "arm7", ARM7, "armv4t-none-eabi", "arm7tdmi", 0x037F8000)
        arm7s = build(a.ndk, tmp, "arm7s", ARM7, "armv4t-none-eabi", "arm7tdmi", 0x037F8000, ("GA_SENSORS",))
        arm9n = build(a.ndk, tmp, "arm9n", ARM9, "armv5te-none-eabi", "arm946e-s", 0x02000000, ("GA_NOISE",))
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    for name, unit in (("ga-test-nds.nds", 0x00), ("ga-test-nds-dsionly.nds", 0x03)):
        with open(os.path.join(a.out, name), "wb") as f:
            f.write(image(arm9, arm7, unit))
    with open(os.path.join(a.out, "ga-test-nds-sensors.nds"), "wb") as f:
        f.write(image(arm9, arm7s, 0))
    # D-133 round 2: same program that also fills 3.5 MiB of main RAM with noise (state-size / compression tests)
    with open(os.path.join(a.out, "ga-test-nds-noise.nds"), "wb") as f:
        f.write(image(arm9n, arm7, 0x00))
    print("wrote %s: arm9=%d arm7=%d bytes" % (a.out, len(arm9), len(arm7)))
    return 0


if __name__ == "__main__":
    sys.exit(main())
