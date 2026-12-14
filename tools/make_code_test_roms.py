# SPDX-License-Identifier: GPL-3.0-only
"""
Writes two tiny self-made test programs that really run on a GB / GBA emulator core (Core Phase 2):

  ga-test-gba.gba  GBA, ARM code: bitmap mode 3. The whole screen is filled with a colour picked from the
                   keys held (none = dark blue, A = green, B = red, A+B = yellow, any direction = white),
                   and the PSG square channel 1 plays a steady tone (so audio can be checked).
  ga-test-gbc.gbc  GBC only, SM83 code: background colour from the GBC palette registers (no key = green, A = red).
  ga-test-gb.gb    GB, SM83 code: the background palette (BGP) follows the keys (none = light, A = dark,
                   B = mid grey) and sound channel 2 plays a steady tone.

Written from the public hardware register descriptions only. They contain no Nintendo logo, no BIOS, no
code or data from any game; mGBA runs them without a BIOS (its HLE BIOS / no boot ROM). Hand-assembled:
every instruction is listed with its encoding below.

Usage: python -I tools/make_code_test_roms.py <out-dir>
"""
import os
import struct
import sys


# ---------------------------------------------------------------- GBA (ARM, little endian) ------------------
def gba_rom() -> bytes:
    # Registers: DISPCNT 0x04000000, KEYINPUT 0x04000130 (0 = pressed),
    # SOUNDCNT_X 0x04000084, SOUNDCNT_L 0x04000080, SOUNDCNT_H 0x04000082,
    # SOUND1CNT_L 0x04000060, SOUND1CNT_H 0x04000062, SOUND1CNT_X 0x04000064. VRAM 0x06000000, 240x160 x 16 bit.
    words = []
    def w(x): words.append(x & 0xFFFFFFFF)
    # The entry branch at 0x08000000 jumps over the header (0xC0 bytes) to code at 0x080000C0.
    # b +0xB8 (target = pc+8+offset*4): offset = (0xC0 - 8) / 4 = 0x2E
    entry = 0xEA00002E
    code = []
    def c(x): code.append(x & 0xFFFFFFFF)
    c(0xE3A00301)  # mov r0, #0x04000000
    c(0xE3A01C04)  # mov r1, #0x400           ; mode 3, BG2 on: 0x0403 built in two steps
    c(0xE2811003)  # add r1, r1, #3
    c(0xE1C010B0)  # strh r1, [r0]            ; DISPCNT = 0x0403
    # sound: master on, both channels full volume, PSG 1 to left + right, 100 % ratio
    c(0xE3A01080)  # mov r1, #0x80
    c(0xE1C018B4)  # strh r1, [r0, #0x84]     ; SOUNDCNT_X = 0x80 (master enable)
    c(0xE3A01C11)  # mov r1, #0x1100          ; enable ch1 right (bit 8) and left (bit 12)
    c(0xE2811077)  # add r1, r1, #0x77        ; volume 7 / 7
    c(0xE1C018B0)  # strh r1, [r0, #0x80]     ; SOUNDCNT_L = 0x1177
    c(0xE3A01002)  # mov r1, #2
    c(0xE1C018B2)  # strh r1, [r0, #0x82]     ; SOUNDCNT_H = 2 (PSG 100 %)
    c(0xE3A01000)  # mov r1, #0
    c(0xE1C016B0)  # strh r1, [r0, #0x60]     ; SOUND1CNT_L = 0 (no sweep)
    c(0xE3A01CF0)  # mov r1, #0xF000          ; envelope volume 15, no decay
    c(0xE2811080)  # add r1, r1, #0x80        ; duty 50 %
    c(0xE1C016B2)  # strh r1, [r0, #0x62]     ; SOUND1CNT_H = 0xF080
    c(0xE3A01B21)  # mov r1, #0x8400          ; restart (bit 15) + frequency 0x400 (~ 128 Hz * ...)
    c(0xE2811C03)  # add r1, r1, #0x300       ; frequency 0x700 (about 440 Hz)
    c(0xE1C016B4)  # strh r1, [r0, #0x64]     ; SOUND1CNT_X
    # main loop
    loop = len(code)
    c(0xE59F2000 + 0)  # ldr r2, [pc, #lit_keys] (patched below)
    c(0xE1D230B0)  # ldrh r3, [r2]            ; KEYINPUT
    c(0xE1E03003)  # mvn r3, r3               ; 1 = pressed
    c(0xE59F4000 + 0)  # ldr r4, [pc, #lit_blue] (patched)
    c(0xE3130001)  # tst r3, #1               ; A
    c(0x159F4000 + 0)  # ldrne r4, [pc, #lit_green] (patched)
    c(0xE3130002)  # tst r3, #2               ; B
    c(0x159F4000 + 0)  # ldrne r4, [pc, #lit_red] (patched)
    c(0xE2035003)  # and r5, r3, #3
    c(0xE3550003)  # cmp r5, #3               ; A + B
    c(0x059F4000 + 0)  # ldreq r4, [pc, #lit_yellow] (patched)
    c(0xE31300F0)  # tst r3, #0xF0            ; any direction
    c(0x159F4000 + 0)  # ldrne r4, [pc, #lit_white] (patched)
    c(0xE1844804)  # orr r4, r4, r4, lsl #16  ; two pixels per word
    c(0xE3A05406)  # mov r5, #0x06000000
    c(0xE3A06B4B)  # mov r6, #0x12C00         ; 240 * 160 pixels * 2 bytes = 76800 bytes
    c(0xE4854004)  # str r4, [r5], #4
    c(0xE2566004)  # subs r6, r6, #4
    c(0x1AFFFFFC)  # bne -4 instructions (to the str)
    c(0xEA000000)  # b loop (patched)
    lits_at = len(code)
    lits = [0x04000130, 0x00005000, 0x000003E0, 0x0000001F, 0x000003FF, 0x00007FFF]  # keys, blue, green, red, yellow, white
    # patch the PC-relative literal loads: offset = lit_addr - (instr_addr + 8)
    def patch(idx, lit_index):
        off = (lits_at + lit_index) * 4 - (idx * 4 + 8)
        assert 0 <= off < 4096
        code[idx] = (code[idx] & 0xFFFFF000) | off
    patch(loop + 0, 0); patch(loop + 3, 1); patch(loop + 5, 2); patch(loop + 7, 3); patch(loop + 10, 4); patch(loop + 12, 5)
    # b loop: offset = (loop - (idx + 2)) in words, 24-bit signed
    bidx = lits_at - 1
    code[bidx] = 0xEA000000 | ((loop - (bidx + 2)) & 0xFFFFFF)
    for x in lits:
        c(x)
    rom = bytearray(0x10000)
    struct.pack_into("<I", rom, 0, entry)
    rom[0xA0:0xAC] = b"GA TEST GBA "
    rom[0xAC:0xB0] = b"ZGAT"
    rom[0xB0:0xB2] = b"00"
    rom[0xB2] = 0x96
    chk = 0
    for i in range(0xA0, 0xBD):
        chk -= rom[i]
    rom[0xBD] = (chk - 0x19) & 0xFF
    for i, x in enumerate(code):
        struct.pack_into("<I", rom, 0xC0 + i * 4, x)
    return bytes(rom)


# ---------------------------------------------------------------- GB (SM83) -----------------------------------
def gb_rom() -> bytes:
    rom = bytearray(0x8000)
    # entry at 0x100: nop; jp 0x150
    rom[0x100:0x104] = bytes([0x00, 0xC3, 0x50, 0x01])
    rom[0x134:0x134 + 11] = b"GA TEST GB "
    rom[0x147] = 0x00  # ROM only
    rom[0x148] = 0x00  # 32 KiB
    x = 0
    for i in range(0x134, 0x14D):
        x = (x - rom[i] - 1) & 0xFF
    rom[0x14D] = x
    p = [
        0x3E, 0x80, 0xE0, 0x26,        # ld a,$80 ; ldh [NR52],a  sound on
        0x3E, 0x77, 0xE0, 0x24,        # ld a,$77 ; ldh [NR50],a  volume
        0x3E, 0x22, 0xE0, 0x25,        # ld a,$22 ; ldh [NR51],a  ch2 left + right
        0x3E, 0x80, 0xE0, 0x16,        # ld a,$80 ; ldh [NR21],a  duty 50 %
        0x3E, 0xF0, 0xE0, 0x17,        # ld a,$F0 ; ldh [NR22],a  volume 15, no envelope
        0x3E, 0x00, 0xE0, 0x18,        # ld a,$00 ; ldh [NR23],a  frequency low
        0x3E, 0x87, 0xE0, 0x19,        # ld a,$87 ; ldh [NR24],a  trigger + frequency high 7 (~ 1 kHz)
        0x3E, 0x91, 0xE0, 0x40,        # ld a,$91 ; ldh [LCDC],a  LCD on, BG on (tiles at $8000 are zero = colour 0)
        # loop (0x150 + 32 = 0x170):
        0x3E, 0x10, 0xE0, 0x00,        # ld a,$10 ; ldh [P1],a    select buttons (P15 low)
        0xF0, 0x00, 0xF0, 0x00,        # ldh a,[P1] twice (settle)
        0x2F, 0xE6, 0x03,              # cpl ; and $03   -> bit0 = A, bit1 = B
        0x06, 0x00,                    # ld b,$00  palette: colour 0 = white
        0xCB, 0x47, 0x28, 0x02,        # bit 0,a ; jr z,+2
        0x06, 0x03,                    # ld b,$03  A: colour 0 = black
        0xCB, 0x4F, 0x28, 0x02,        # bit 1,a ; jr z,+2
        0x06, 0x02,                    # ld b,$02  B: colour 0 = dark grey
        0x78, 0xE0, 0x47,              # ld a,b ; ldh [BGP],a
        0x18, 0x00,                    # jr loop (patched)
    ]
    loop_off = 32
    jr_at = len(p) - 2
    p[jr_at + 1] = (loop_off - (jr_at + 2)) & 0xFF
    rom[0x150:0x150 + len(p)] = bytes(p)
    # global checksum (not checked by emulators, filled for completeness)
    s = sum(rom) - rom[0x14E] - rom[0x14F]
    rom[0x14E] = (s >> 8) & 0xFF
    rom[0x14F] = s & 0xFF
    return bytes(rom)


# ---------------------------------------------------------------- GBC (SM83, colour mode) ---------------------
def gbc_rom() -> bytes:
    """GBC-only program (header 0x143 = 0xC0): background colour 0 is set through the GBC palette registers
    BCPS / BCPD (0xFF68 / 0xFF69), which the original GB does not have. No key = green (0x03E0), A = red (0x001F).
    The palette is written only during vertical blank (LY >= 144), when palette RAM is accessible."""
    rom = bytearray(0x8000)
    rom[0x100:0x104] = bytes([0x00, 0xC3, 0x50, 0x01])
    rom[0x134:0x134 + 11] = b"GA TEST GBC"
    rom[0x143] = 0xC0  # GBC only
    rom[0x147] = 0x00
    rom[0x148] = 0x00
    code, labels, fixups = [], {}, []
    def emit(*b): code.extend(b)
    def label(n): labels[n] = len(code)
    def jr(op, target): emit(op, 0); fixups.append((len(code) - 1, target))
    emit(0x3E, 0x91, 0xE0, 0x40)                 # ld a,$91 ; ldh [LCDC],a
    label("loop")
    emit(0xF0, 0x44, 0xFE, 0x90); jr(0x38, "loop")  # ldh a,[LY] ; cp 144 ; jr c,loop
    emit(0x3E, 0x10, 0xE0, 0x00)                 # ld a,$10 ; ldh [P1],a  (buttons)
    emit(0xF0, 0x00, 0xF0, 0x00)                 # ldh a,[P1] x2
    emit(0x2F, 0xE6, 0x01)                       # cpl ; and $01 (A)
    jr(0x20, "red")                              # jr nz,red
    emit(0x06, 0xE0, 0x0E, 0x03)                 # ld b,$E0 ; ld c,$03  green 0x03E0
    jr(0x18, "write")                            # jr write
    label("red")
    emit(0x06, 0x1F, 0x0E, 0x00)                 # ld b,$1F ; ld c,$00  red 0x001F
    label("write")
    emit(0x3E, 0x80, 0xE0, 0x68)                 # ld a,$80 ; ldh [BCPS],a (index 0, auto-increment)
    emit(0x78, 0xE0, 0x69, 0x79, 0xE0, 0x69)     # ld a,b ; ldh [BCPD],a ; ld a,c ; ldh [BCPD],a
    jr(0x18, "loop")                             # jr loop
    for at, target in fixups:
        code[at] = (labels[target] - (at + 1)) & 0xFF
    rom[0x150:0x150 + len(code)] = bytes(code)
    x = 0
    for i in range(0x134, 0x14D):
        x = (x - rom[i] - 1) & 0xFF
    rom[0x14D] = x
    sm = sum(rom) - rom[0x14E] - rom[0x14F]
    rom[0x14E] = (sm >> 8) & 0xFF
    rom[0x14F] = sm & 0xFF
    return bytes(rom)


# ---------------------------------------------------------------- M-2 save test programs ----------------------
# Three more self-made programs for the cartridge save tests (D-123 §11 M-2). Each one, when it starts:
#   save[0] = save[0] + 1 (boot counter; fresh save memory reads 0xFF, so the first boot stores 0x00)
#   save[1] = 0x47 (marker)
# and while running: A held -> save[2] = 0x5A, B held -> save[2] = 0xA5.
#   ga-test-gba-sram.gba   GBA, plain byte writes to the SRAM area 0x0E000000 (mGBA detects SRAM on first access)
#   ga-test-gba-flash.gba  GBA, every write uses the flash program command (0xAA @5555, 0x55 @2AAA, 0xA0 @5555);
#                          the very first access is a flash command, so mGBA detects Flash, not SRAM
#   ga-test-gb-save.gb     GB, MBC1 + RAM + battery (header 0x147 = 0x03, 8 KiB RAM), RAM enabled via 0x0000 = 0x0A
# Written from public register / cartridge descriptions only; no game code, no logo, no BIOS.

_COND = {"al": 0xE, "eq": 0x0, "ne": 0x1}


class _Arm:
    """Tiny ARM (A32) assembler for the few instruction forms the test programs use."""

    def __init__(self):
        self.code, self.lits, self.lit_fix, self.b_fix, self.labels = [], [], [], [], {}

    def label(self, name):
        self.labels[name] = len(self.code)

    @staticmethod
    def _imm(v):
        v &= 0xFFFFFFFF
        for rot in range(16):
            x = ((v << (2 * rot)) | (v >> (32 - 2 * rot))) & 0xFFFFFFFF if rot else v
            if x < 256:
                return (rot << 8) | x
        raise ValueError(hex(v))

    def _dp(self, op, rd, rn, v, s=0, cond="al"):
        self.code.append(_COND[cond] << 28 | 1 << 25 | op << 21 | s << 20 | rn << 16 | rd << 12 | self._imm(v))

    def mov(self, rd, v, cond="al"): self._dp(13, rd, 0, v, cond=cond)
    def add(self, rd, rn, v): self._dp(4, rd, rn, v)
    def and_(self, rd, rn, v): self._dp(0, rd, rn, v)
    def tst(self, rn, v): self._dp(8, 0, rn, v, s=1)
    def mvn_reg(self, rd, rm): self.code.append(0xE1E00000 | rd << 12 | rm)

    def ldrb(self, rd, rn, off=0, cond="al"): self.code.append(_COND[cond] << 28 | 0x05D00000 | rn << 16 | rd << 12 | off)
    def strb(self, rd, rn, off=0, cond="al"): self.code.append(_COND[cond] << 28 | 0x05C00000 | rn << 16 | rd << 12 | off)
    def ldrh(self, rd, rn): self.code.append(0xE1D000B0 | rn << 16 | rd << 12)

    def ldr_lit(self, rd, value):
        if value not in self.lits:
            self.lits.append(value)
        self.lit_fix.append((len(self.code), self.lits.index(value)))
        self.code.append(0xE59F0000 | rd << 12)

    def b(self, name):
        self.b_fix.append((len(self.code), name))
        self.code.append(0xEA000000)

    def words(self):
        base = len(self.code)
        out = list(self.code)
        for at, li in self.lit_fix:
            off = (base + li) * 4 - (at * 4 + 8)
            assert 0 <= off < 4096
            out[at] |= off
        for at, name in self.b_fix:
            out[at] |= (self.labels[name] - (at + 2)) & 0xFFFFFF
        return out + self.lits


def _gba_image(words, title, code4, blobs=None):
    rom = bytearray(0x10000)
    struct.pack_into("<I", rom, 0, 0xEA00002E)  # b 0x080000C0 (over the header)
    rom[0xA0:0xAC] = title.ljust(12)[:12].encode("ascii")
    rom[0xAC:0xB0] = code4.encode("ascii")
    rom[0xB0:0xB2] = b"00"
    rom[0xB2] = 0x96
    chk = 0
    for i in range(0xA0, 0xBD):
        chk -= rom[i]
    rom[0xBD] = (chk - 0x19) & 0xFF
    for i, x in enumerate(words):
        struct.pack_into("<I", rom, 0xC0 + i * 4, x)
    assert 0xC0 + len(words) * 4 <= 0x1000, "code runs into the data tables"
    for off, data in (blobs or {}).items():
        rom[off:off + len(data)] = data
    return bytes(rom)


def gba_sram_rom() -> bytes:
    a = _Arm()
    a.ldr_lit(0, 0x0E000000)       # r0 = save memory
    a.ldr_lit(2, 0x04000130)       # r2 = KEYINPUT
    a.ldrb(1, 0)                   # boot counter
    a.add(1, 1, 1); a.and_(1, 1, 0xFF)
    a.strb(1, 0, 0)
    a.mov(4, 0x47); a.strb(4, 0, 1)
    a.label("loop")
    a.ldrh(3, 2); a.mvn_reg(3, 3)  # 1 = pressed
    a.tst(3, 1); a.mov(4, 0x5A, "ne"); a.strb(4, 0, 2, "ne")
    a.tst(3, 2); a.mov(4, 0xA5, "ne"); a.strb(4, 0, 2, "ne")
    a.b("loop")
    return _gba_image(a.words(), "GA SAVE SRAM", "ZGAS")


def gba_flash_rom() -> bytes:
    a = _Arm()
    a.ldr_lit(0, 0x0E000000)
    a.ldr_lit(2, 0x04000130)
    a.ldr_lit(6, 0x0E005555)
    a.ldr_lit(7, 0x0E002AAA)

    def command(byte, cond="al"):
        a.mov(8, 0xAA, cond); a.strb(8, 6, 0, cond)
        a.mov(8, 0x55, cond); a.strb(8, 7, 0, cond)
        a.mov(8, byte, cond); a.strb(8, 6, 0, cond)

    command(0xF0)                  # first access = a flash command (terminate): mGBA detects Flash
    a.ldrb(1, 0)
    a.add(1, 1, 1); a.and_(1, 1, 0xFF)
    command(0xA0); a.strb(1, 0, 0)
    a.mov(4, 0x47); command(0xA0); a.strb(4, 0, 1)
    a.label("loop")
    a.ldrh(3, 2); a.mvn_reg(3, 3)
    a.tst(3, 1); a.mov(4, 0x5A, "ne"); command(0xA0, "ne"); a.strb(4, 0, 2, "ne")
    a.tst(3, 2); a.mov(4, 0xA5, "ne"); command(0xA0, "ne"); a.strb(4, 0, 2, "ne")
    a.b("loop")
    return _gba_image(a.words(), "GA SAVE FLSH", "ZGAF")


def gb_save_rom() -> bytes:
    rom = bytearray(0x8000)
    rom[0x100:0x104] = bytes([0x00, 0xC3, 0x50, 0x01])   # nop ; jp $0150
    rom[0x134:0x134 + 11] = b"GA SAVE GB "
    rom[0x147] = 0x03  # MBC1 + RAM + battery
    rom[0x148] = 0x00  # 32 KiB ROM
    rom[0x149] = 0x02  # 8 KiB RAM
    p = [
        0x3E, 0x0A, 0xEA, 0x00, 0x00,        # ld a,$0A ; ld [$0000],a   RAM enable
        0xFA, 0x00, 0xA0, 0x3C, 0xEA, 0x00, 0xA0,  # ld a,[$A000] ; inc a ; ld [$A000],a
        0x3E, 0x47, 0xEA, 0x01, 0xA0,        # ld a,$47 ; ld [$A001],a
        # loop (offset 17):
        0x3E, 0x10, 0xE0, 0x00,              # select buttons
        0xF0, 0x00, 0xF0, 0x00,              # read P1 twice
        0x2F, 0xE6, 0x03, 0x47,              # cpl ; and $03 ; ld b,a
        0xCB, 0x40, 0x28, 0x05,              # bit 0,b ; jr z,+5
        0x3E, 0x5A, 0xEA, 0x02, 0xA0,        # ld a,$5A ; ld [$A002],a
        0xCB, 0x48, 0x28, 0x05,              # bit 1,b ; jr z,+5
        0x3E, 0xA5, 0xEA, 0x02, 0xA0,        # ld a,$A5 ; ld [$A002],a
        0x18, 0x00,                          # jr loop (patched)
    ]
    loop_off = 17
    p[-1] = (loop_off - len(p)) & 0xFF
    rom[0x150:0x150 + len(p)] = bytes(p)
    x = 0
    for i in range(0x134, 0x14D):
        x = (x - rom[i] - 1) & 0xFF
    rom[0x14D] = x
    s = sum(rom) - rom[0x14E] - rom[0x14F]
    rom[0x14E] = (s >> 8) & 0xFF
    rom[0x14F] = s & 0xFF
    return bytes(rom)


# ---------------------------------------------------------------- M-3 input / timing test programs ------------
# The program itself counts, once per emulated frame (synchronised to the start of vertical blank), the frames and
# every press and release edge of every key, so turbo, speed and input paths are measured inside the emulated game,
# not from what the frontend shows.
#   ga-test-gba-input.gba  GBA, EWRAM 0x02000000: +0 frames (u32), +4 keys of the last frame, +0x10 + 4*i presses of
#                          key i (u32), +0x40 + 4*i releases; i = A B Select Start Right Left Up Down R L (KEYINPUT order)
#   ga-test-gb-input.gb    GB (and ga-test-gbc-input.gbc, the same code marked GBC), WRAM 0xC000: +0 frames (u16),
#                          +2 keys of the last frame, +0x10 + 2*i presses (u16), +0x30 + 2*i releases;
#                          i = Right Left Up Down A B Select Start

def _arm_ext(a):
    def dp_reg(op, rd, rn, rm, s=0, sh=0, typ=0, cond="al"):
        a.code.append(_COND[cond] << 28 | op << 21 | s << 20 | rn << 16 | rd << 12 | sh << 7 | typ << 5 | rm)
    def dp_imm(op, rd, rn, v, s=0, cond="al"):
        a.code.append(_COND[cond] << 28 | 1 << 25 | op << 21 | s << 20 | rn << 16 | rd << 12 | a._imm(v))
    a.addc = lambda rd, rn, v, cond="al": dp_imm(4, rd, rn, v, cond=cond)
    a.subs = lambda rd, rn, v: dp_imm(2, rd, rn, v, s=1)
    a.cmp = lambda rn, v: dp_imm(10, 0, rn, v, s=1)
    a.and_reg = lambda rd, rn, rm: dp_reg(0, rd, rn, rm)
    a.bic_reg = lambda rd, rn, rm: dp_reg(14, rd, rn, rm)
    a.lsr1 = lambda rd: dp_reg(13, rd, 0, rd, sh=1, typ=1)
    a.ldr_off = lambda rd, rn, off: a.code.append(0xE5900000 | rn << 16 | rd << 12 | off)
    a.str_off = lambda rd, rn, off: a.code.append(0xE5800000 | rn << 16 | rd << 12 | off)
    a.ldr_reg = lambda rd, rn, rm, cond="al": a.code.append(_COND[cond] << 28 | 0x07900000 | rn << 16 | rd << 12 | rm)
    a.str_reg = lambda rd, rn, rm, cond="al": a.code.append(_COND[cond] << 28 | 0x07800000 | rn << 16 | rd << 12 | rm)
    a.str_post = lambda rd, rn, off: a.code.append(0xE4800000 | rn << 16 | rd << 12 | off)
    a.ldrh_off = lambda rd, rn, off: a.code.append(0xE1D000B0 | rn << 16 | rd << 12 | (off >> 4) << 8 | (off & 15))
    def bcond(cond, name):
        a.b_fix.append((len(a.code), name)); a.code.append(_COND[cond] << 28 | 0x0A000000)
    a.bcond = bcond
    return a


def gba_input_rom(sram: bool = False) -> bytes:
    """sram=True (ga-test-gba-rewind.gba, M-4): the cartridge save is touched only by a press of A (save[0] += 1,
    save[1] = 0x47), so mGBA keeps the save type undetected until then: a snapshot from before the first press has
    another save type than the running game (the rewind / state-load SAV safety check)."""
    a = _arm_ext(_Arm())
    if sram:
        a.ldr_lit(14, 0x0E000000)
    a.ldr_lit(0, 0x02000000)
    a.ldr_lit(1, 0x04000000)
    a.ldr_lit(2, 0x04000130)
    a.ldr_lit(12, 0x3FF)
    a.mov(3, 0); a.mov(4, 0x80); a.ldr_lit(5, 0x02000000)
    a.label("clr"); a.str_post(3, 5, 4); a.subs(4, 4, 4); a.bcond("ne", "clr")
    a.label("frame")
    a.label("w1"); a.ldrh_off(3, 1, 6); a.cmp(3, 160); a.bcond("eq", "w1")   # leave line 160 first
    a.label("w2"); a.ldrh_off(3, 1, 6); a.cmp(3, 160); a.bcond("ne", "w2")   # then wait for the start of vblank
    a.ldr_off(3, 0, 0); a.addc(3, 3, 1); a.str_off(3, 0, 0)               # frames += 1
    a.ldrh(3, 2); a.mvn_reg(3, 3); a.and_reg(3, 3, 12)                    # r3 = keys held (1 = pressed)
    a.ldr_off(5, 0, 4); a.str_off(3, 0, 4)                                # r5 = keys of the last frame
    a.bic_reg(6, 3, 5); a.bic_reg(7, 5, 3)                                # r6 = pressed now, r7 = released now
    if sram:  # A pressed now: save[0] += 1, save[1] = 0x47 (first access of the save memory = SRAM detected)
        a.tst(6, 1); a.ldrb(11, 14, 0, "ne"); a.addc(11, 11, 1, "ne"); a.strb(11, 14, 0, "ne")
        a.mov(11, 0x47, "ne"); a.strb(11, 14, 1, "ne")
    a.mov(8, 0x10); a.mov(9, 0x40); a.mov(10, 10)
    a.label("bits")
    a.tst(6, 1); a.ldr_reg(11, 0, 8, "ne"); a.addc(11, 11, 1, "ne"); a.str_reg(11, 0, 8, "ne")
    a.tst(7, 1); a.ldr_reg(11, 0, 9, "ne"); a.addc(11, 11, 1, "ne"); a.str_reg(11, 0, 9, "ne")
    a.lsr1(6); a.lsr1(7)
    a.addc(8, 8, 4); a.addc(9, 9, 4)
    a.subs(10, 10, 1); a.bcond("ne", "bits")
    a.b("frame")
    return _gba_image(a.words(), "GA REWIND  " if sram else "GA INPUT GBA", "ZGAR" if sram else "ZGAI")


# ---------------------------------------------------------------- M-1 leftover: EEPROM through the real protocol ----
# ga-test-gba-eeprom.gba (ZGAE) talks to the cartridge EEPROM the way GBA games do: DMA3 of 16-bit words to / from
# 0x0D000000 (bit 0 of each word is one serial bit). At boot it reads block 0 and block 0x3FF into EWRAM
# (+0x100 and +0x200, 68 words each: 4 dummy bits, then 64 data bits, most significant first); A writes block 0 with
# "GA-EEP-A", B writes block 0x3FF (beyond 512 bytes: an 8 KiB chip) with "GA-EEP-B". EWRAM +0: boots (u32),
# +4: writes done (u32). Address width: 14 bits (8 KiB request format).

EEPROM_A = b"GA-EEP-A"
EEPROM_B = b"GA-EEP-B"


def _eeprom_bits(addr, data=None, width=14):
    bits = [1, 0] if data is not None else [1, 1]
    bits += [(addr >> (width - 1 - i)) & 1 for i in range(width)]
    if data is not None:
        for byte in data:
            bits += [(byte >> (7 - i)) & 1 for i in range(8)]
    bits += [0]
    return b"".join(struct.pack("<H", b) for b in bits)


def gba_eeprom_rom(small=False) -> bytes:
    """small=True (D-132 §11): ga-test-gba-eeprom512.gba (ZGAF), the 512-byte chip: 6-bit addresses, blocks 0 and 0x3F
    only (bytes 0 and 0x1F8), so the core has no reason to grow it to 8 KiB. Same program otherwise."""
    T_WA, T_WB, T_R0, T_R3 = 0x1000, 0x1100, 0x1200, 0x1240     # ROM offsets of the bit tables
    w, hi = (6, 0x3F) if small else (14, 0x3FF)
    blobs = {T_WA: _eeprom_bits(0, EEPROM_A, w), T_WB: _eeprom_bits(hi, EEPROM_B, w), T_R0: _eeprom_bits(0, None, w), T_R3: _eeprom_bits(hi, None, w)}
    nw, nr = 2 + w + 64 + 1, 2 + w + 1
    assert len(blobs[T_WA]) == nw * 2 and len(blobs[T_R0]) == nr * 2
    a = _arm_ext(_Arm())
    a.ldr_lit(0, 0x02000000)
    a.ldr_lit(2, 0x04000130)
    a.ldr_lit(6, 0x040000D4)        # DMA3 source / dest / count+control

    def dma(src, dst, n):
        a.ldr_lit(4, src); a.ldr_lit(5, dst); a.str_off(4, 6, 0); a.str_off(5, 6, 4)
        a.ldr_lit(7, 0x80000000 | n); a.str_off(7, 6, 8)           # enable, immediate, 16-bit, both addresses up
        lbl = "dma%d" % len(a.code)
        a.label(lbl); a.ldr_off(7, 6, 8); a.ldr_lit(8, 0x80000000); a.and_reg(7, 7, 8); a.cmp(7, 0); a.bcond("ne", lbl)

    dma(0x08000000 + T_R0, 0x0D000000, nr); dma(0x0D000000, 0x02000100, 68)
    dma(0x08000000 + T_R3, 0x0D000000, nr); dma(0x0D000000, 0x02000200, 68)
    a.ldr_off(3, 0, 0); a.addc(3, 3, 1); a.str_off(3, 0, 0)       # boots += 1
    a.label("loop")
    a.ldrh(3, 2); a.mvn_reg(3, 3)
    a.tst(3, 1); a.bcond("eq", "noA")
    dma(0x08000000 + T_WA, 0x0D000000, nw)
    a.ldr_off(3, 0, 4); a.addc(3, 3, 1); a.str_off(3, 0, 4)
    a.label("relA"); a.ldrh(3, 2); a.mvn_reg(3, 3); a.tst(3, 1); a.bcond("ne", "relA")
    a.label("noA")
    a.ldrh(3, 2); a.mvn_reg(3, 3)
    a.tst(3, 2); a.bcond("eq", "loop")
    dma(0x08000000 + T_WB, 0x0D000000, nw)
    a.ldr_off(3, 0, 4); a.addc(3, 3, 1); a.str_off(3, 0, 4)
    a.label("relB"); a.ldrh(3, 2); a.mvn_reg(3, 3); a.tst(3, 2); a.bcond("ne", "relB")
    a.b("loop")
    return _gba_image(a.words(), "GA EEPROM512" if small else "GA EEPROM   ", "ZGAF" if small else "ZGAE", blobs)


# ---------------------------------------------------------------- M-7: A/V sync markers on the real core ------------
# ga-test-gba-avsync.gba (ZGAV): the same marker pattern as MockCore's mock.sync=1 (tools/longrun/av_sync.py), made
# by the emulated GBA itself: mode 0 with no background, so the whole picture is the backdrop colour (palette entry 0).
# Every 120 frames (counted at the start of vertical blank) the backdrop turns white for 6 frames and, on exactly the
# same frames, PSG channel 1 (a steady ~1 kHz square wave, 131072 / (2048 - 0x77D) Hz) is routed to both speakers;
# otherwise black and silent. Every 600 frames (10 s) the battery SRAM is written (save[0] += 1, save[1] = 0x47), so a
# long run keeps a real save changing. EWRAM +0: frames (u32), +4: markers (u32), +8: SRAM writes (u32).

def gba_avsync_rom(variable=False) -> bytes:
    a = _arm_ext(_Arm())
    strh = lambda rd, rn, off: a.code.append(0xE1C000B0 | rn << 16 | rd << 12 | (off >> 4) << 8 | (off & 15))
    a.ldr_lit(0, 0x02000000)
    a.ldr_lit(1, 0x04000000)
    a.ldr_lit(9, 0x05000000)
    a.ldr_lit(14, 0x0E000000)
    a.mov(3, 0); strh(3, 1, 0)                              # DISPCNT = 0: mode 0, no background = backdrop only
    strh(3, 9, 0)                                           # backdrop black
    a.mov(4, 0x30); a.ldr_lit(5, 0x02000000)
    a.label("clr"); a.str_post(3, 5, 4); a.subs(4, 4, 4); a.bcond("ne", "clr")
    a.mov(3, 0x80); strh(3, 1, 0x84)                        # SOUNDCNT_X: master on
    a.mov(3, 0x77); strh(3, 1, 0x80)                        # SOUNDCNT_L: volume 7/7, channel 1 not routed (silent)
    a.mov(3, 2); strh(3, 1, 0x82)                           # SOUNDCNT_H: PSG 100 %
    a.mov(3, 0); strh(3, 1, 0x60)                           # SOUND1CNT_L: no sweep
    a.ldr_lit(3, 0xF080); strh(3, 1, 0x62)                  # SOUND1CNT_H: volume 15, no decay, duty 50 %
    a.ldr_lit(3, 0x877D); strh(3, 1, 0x64)                  # SOUND1CNT_X: restart, ~1 kHz, no length stop
    a.mov(10, 0)                                            # frames to the next marker (first one right away)
    a.ldr_lit(11, 600)                                      # frames to the next SRAM write
    a.ldr_lit(12, 0x7FFF); a.ldr_lit(13, 0x1177)
    a.label("frame")
    a.label("w1"); a.ldrh_off(3, 1, 6); a.cmp(3, 160); a.bcond("eq", "w1")
    a.label("w2"); a.ldrh_off(3, 1, 6); a.cmp(3, 160); a.bcond("ne", "w2")
    a.ldr_off(3, 0, 0); a.addc(3, 3, 1); a.str_off(3, 0, 0)          # frames += 1
    a.cmp(10, 0); a.bcond("ne", "noOn")
    strh(12, 9, 0); strh(13, 1, 0x80)                                 # white + tone on
    if variable:
        # Incommensurate periods and wide pulses survive 8x emulation at 30 fps.
        a.ldr_off(3, 0, 4)
        a.tst(3, 1); a.mov(10, 157, "eq"); a.mov(10, 181, "ne")
        a.tst(3, 2); a.addc(10, 10, 11, "ne")
        a.tst(3, 1); a.mov(7, 37, "eq"); a.mov(7, 53, "ne")
        a.tst(3, 2); a.addc(7, 7, 14, "ne")
    else:
        a.mov(10, 120)
    a.ldr_off(3, 0, 4); a.addc(3, 3, 1); a.str_off(3, 0, 4)          # markers += 1
    a.label("noOn")
    if variable:
        # Backdrop low five bits count frames, high ten bits and the tone mark each pulse.
        a.ldr_off(3, 0, 0); a.and_(3, 3, 31)
        a.cmp(7, 0); a.bcond("eq", "quiet")
        a.subs(7, 7, 1); a.ldr_lit(6, 0x7FE0)
        a.code.append(0xE1833006)  # orr r3,r3,r6
        strh(3, 9, 0); a.b("noOff")
        a.label("quiet"); strh(3, 9, 0); a.mov(3, 0x77); strh(3, 1, 0x80)
    else:
        a.cmp(10, 114); a.bcond("ne", "noOff")
        a.mov(3, 0); strh(3, 9, 0); a.mov(3, 0x77); strh(3, 1, 0x80)
    a.label("noOff")
    a.subs(10, 10, 1)
    a.subs(11, 11, 1); a.bcond("ne", "frame")
    a.ldr_lit(11, 600)
    a.ldrb(3, 14, 0); a.add(3, 3, 1); a.and_(3, 3, 0xFF); a.strb(3, 14, 0)
    a.mov(3, 0x47); a.strb(3, 14, 1)
    a.ldr_off(3, 0, 8); a.addc(3, 3, 1); a.str_off(3, 0, 8)          # SRAM writes += 1
    a.b("frame")
    if variable:
        return _gba_image(a.words(), "GA AV PHASE ", "ZGAQ")
    return _gba_image(a.words(), "GA AV SYNC  ", "ZGAV")


# ---------------------------------------------------------------- M-6: a detailed still picture on the real core -----
# ga-test-gba-pattern.gba (ZGAP): mode 3 bitmap, drawn once: 8x8 white checker squares on a colour gradient (blue
# follows x, green follows y, a little red), so the front-end picture tests that need edges and many colours (filters,
# colour adjustment, ambient background, scaling) have them on the real core too. ga-test-gba.gba is one flat colour.
# PSG channel 1 plays the same steady tone as ga-test-gba.gba.

def gba_pattern_rom() -> bytes:
    a = _arm_ext(_Arm())
    dpr = lambda op, rd, rn, rm, sh=0, cond="al": a.code.append(_COND[cond] << 28 | op << 21 | rn << 16 | rd << 12 | sh << 7 | rm)
    strh_post2 = lambda rd, rn: a.code.append(0xE0C000B2 | rn << 16 | rd << 12)
    a.ldr_lit(0, 0x04000000)
    a.ldr_lit(3, 0x0403); a.code.append(0xE1C030B0)        # strh r3, [r0]: DISPCNT = mode 3, BG2 on
    # the same steady PSG channel 1 tone as ga-test-gba.gba (recording and audio paths get sound)
    strh = lambda rd, rn, off: a.code.append(0xE1C000B0 | rn << 16 | rd << 12 | (off >> 4) << 8 | (off & 15))
    a.mov(3, 0x80); strh(3, 0, 0x84)
    a.ldr_lit(3, 0x1177); strh(3, 0, 0x80)
    a.mov(3, 2); strh(3, 0, 0x82)
    a.mov(3, 0); strh(3, 0, 0x60)
    a.ldr_lit(3, 0xF080); strh(3, 0, 0x62)
    a.ldr_lit(3, 0x8700); strh(3, 0, 0x64)
    a.ldr_lit(5, 0x06000000)
    a.ldr_lit(10, 0x7C00); a.ldr_lit(11, 0x03E0); a.ldr_lit(12, 0x7FFF)
    a.mov(2, 0)                                            # y
    a.label("row"); a.mov(1, 0)                            # x
    a.label("px")
    dpr(1, 3, 1, 2)                                        # r3 = x ^ y
    dpr(13, 4, 0, 1, sh=7); dpr(0, 4, 4, 10)               # r4 = (x << 7) & 0x7C00  (blue)
    dpr(13, 6, 0, 2, sh=2); dpr(0, 6, 6, 11)               # r6 = (y << 2) & 0x03E0  (green)
    dpr(12, 4, 4, 6); a.code.append(0xE3844010)            # r4 |= r6; orr r4, r4, #0x10 (red)
    a.tst(3, 8); dpr(13, 4, 0, 12, cond="ne")              # checker square: white
    strh_post2(4, 5)
    a.addc(1, 1, 1); a.cmp(1, 240); a.bcond("ne", "px")
    a.addc(2, 2, 1); a.cmp(2, 160); a.bcond("ne", "row")
    a.label("idle"); a.b("idle")
    return _gba_image(a.words(), "GA PATTERN  ", "ZGAP")


def _sm83(items):
    """items: ints (bytes), ("L", name) labels, ("jr", opcode, name) relative jumps."""
    out, labels, fix = [], {}, []
    for it in items:
        if isinstance(it, int):
            out.append(it)
        elif it[0] == "L":
            labels[it[1]] = len(out)
        else:
            out.append(it[1]); fix.append((len(out), it[2])); out.append(0)
    for at, name in fix:
        d = labels[name] - (at + 1)
        assert -128 <= d <= 127, name
        out[at] = d & 0xFF
    return bytes(out)


def _gb_input(gbc: bool) -> bytes:
    rom = bytearray(0x8000)
    rom[0x100:0x104] = bytes([0x00, 0xC3, 0x50, 0x01])
    rom[0x134:0x134 + 11] = b"GA INPUT GB"
    if gbc:
        rom[0x143] = 0x80
    rom[0x147] = 0x00
    rom[0x148] = 0x00
    J = lambda op, n: ("jr", op, n)
    p = _sm83([
        0x31, 0xFE, 0xDF,                    # ld sp,$DFFE
        0x3E, 0x91, 0xE0, 0x40,              # LCD on (LY must run)
        0xAF, 0x21, 0x00, 0xC0, 0x06, 0x60,  # xor a ; ld hl,$C000 ; ld b,$60
        ("L", "clr"), 0x22, 0x05, J(0x20, "clr"),
        ("L", "frame"),
        ("L", "w1"), 0xF0, 0x44, 0xFE, 0x90, J(0x28, "w1"),   # leave line 144 first
        ("L", "w2"), 0xF0, 0x44, 0xFE, 0x90, J(0x20, "w2"),   # wait for the start of vblank
        0x21, 0x00, 0xC0, 0x34, 0x20, 0x02, 0x23, 0x34,       # frames += 1 (u16)
        0x3E, 0x10, 0xE0, 0x00, 0xF0, 0x00, 0xF0, 0x00, 0x2F, 0xE6, 0x0F, 0xCB, 0x37, 0x47,  # b = buttons << 4
        0x3E, 0x20, 0xE0, 0x00, 0xF0, 0x00, 0xF0, 0x00, 0x2F, 0xE6, 0x0F, 0xB0, 0x47,        # b |= directions
        0x3E, 0x30, 0xE0, 0x00,
        0xFA, 0x02, 0xC0, 0x4F,              # c = last keys
        0x78, 0xEA, 0x02, 0xC0,              # store keys
        0x79, 0x2F, 0xA0, 0x57,              # d = pressed
        0x78, 0x2F, 0xA1, 0x5F,              # e = released
        0x21, 0x10, 0xC0, 0x06, 0x08,        # hl = presses ; b = 8
        ("L", "bits"),
        0xCB, 0x3A, J(0x30, "np"),           # srl d ; jr nc
        0xE5, 0x34, J(0x20, "np1"), 0x23, 0x34, ("L", "np1"), 0xE1,
        ("L", "np"),
        0xE5, 0x7D, 0xC6, 0x20, 0x6F,        # push hl ; l += $20 (releases)
        0xCB, 0x3B, J(0x30, "nr"),           # srl e ; jr nc
        0x34, J(0x20, "nr"), 0x23, 0x34,
        ("L", "nr"), 0xE1, 0x23, 0x23,       # pop hl ; next counter
        0x05, J(0x20, "bits"),
        J(0x18, "frame"),
    ])
    rom[0x150:0x150 + len(p)] = p
    x = 0
    for i in range(0x134, 0x14D):
        x = (x - rom[i] - 1) & 0xFF
    rom[0x14D] = x
    s = sum(rom) - rom[0x14E] - rom[0x14F]
    rom[0x14E] = (s >> 8) & 0xFF
    rom[0x14F] = s & 0xFF
    return bytes(rom)


def gb_input_rom() -> bytes: return _gb_input(False)
def gbc_input_rom() -> bytes: return _gb_input(True)


# ---------------------------------------------------------------- D-126: cartridge motion sensors ------------------
# ga-test-gba-motion.gba (ZGAM): reads a GBA tilt sensor (writes 0x55 / 0xAA to 0x0E008000 / 0x0E008100, then the
# four bytes at 0x0E008200..0x0E008500) and a GPIO gyro sensor (0x080000C4: pin 0 latches a sample, pin 1 clocks,
# pin 2 carries the 16 bits, most significant first) over and over. EWRAM 0x02000000: +0 passes (u32), +4..+7 the
# tilt bytes (X low, X high | 0x80 ready, Y low, Y high), +8 / +9 the gyro sample (low, high). The cartridge hardware
# is not announced by the header (no game code of a real cartridge is used): the host sets it with the mGBA option
# gba.hardware = "tilt,gyro" and gba.saveType = "eeprom" (a tilt cartridge has no SRAM at 0x0E000000).
# ga-test-gb-mbc7.gb: GB, cartridge type 0x22 (MBC7, accelerometer): enables the sensor (0x0000 = 0x0A, 0x4000 =
# 0x40), latches (0xA000 = 0x55, 0xA010 = 0xAA) and copies 0xA020..0xA050 (X low, X high, Y low, Y high) to WRAM
# 0xC004..0xC007 over and over; 0xC000 counts the passes. Written from public hardware descriptions only.


def gba_motion_rom() -> bytes:
    a = _arm_ext(_Arm())
    strh = lambda rd, rn, off: a.code.append(0xE1C000B0 | rn << 16 | rd << 12 | (off >> 4) << 8 | (off & 15))
    add_reg = lambda rd, rn, rm: a.code.append(0xE0800000 | rn << 16 | rd << 12 | rm)
    lsr8 = lambda rd: a.code.append(0xE1A00000 | rd << 12 | 8 << 7 | 1 << 5 | rd)
    a.ldr_lit(0, 0x02000000)
    a.ldr_lit(1, 0x0E008000)
    a.ldr_lit(2, 0x080000C4)
    a.mov(3, 3); strh(3, 2, 2)                     # direction: pins 0 and 1 out, pin 2 in
    a.mov(3, 1); strh(3, 2, 4)                     # GPIO readable
    a.label("loop")
    a.ldr_off(3, 0, 0); a.addc(3, 3, 1); a.str_off(3, 0, 0)
    a.mov(3, 0x55); a.strb(3, 1, 0)
    a.ldr_lit(4, 0x0E008100); a.mov(3, 0xAA); a.strb(3, 4, 0)
    for i, reg in enumerate((0x0E008200, 0x0E008300, 0x0E008400, 0x0E008500)):
        a.ldr_lit(4, reg); a.ldrb(3, 4, 0); a.strb(3, 0, 4 + i)
    a.mov(6, 0)
    a.mov(3, 1); strh(3, 2, 0)                     # latch: bit 15 appears on pin 2
    a.mov(7, 16)
    a.label("bit")
    a.ldrh_off(3, 2, 0)
    add_reg(6, 6, 6)
    a.tst(3, 4); a.addc(6, 6, 1, "ne")
    a.mov(3, 2); strh(3, 2, 0); a.mov(3, 0); strh(3, 2, 0)   # clock high, low: the next bit
    a.subs(7, 7, 1); a.bcond("ne", "bit")
    a.strb(6, 0, 8); lsr8(6); a.strb(6, 0, 9)
    a.b("loop")
    return _gba_image(a.words(), "GA MOTION   ", "ZGAM")


def gb_mbc7_rom() -> bytes:
    rom = bytearray(0x8000)
    rom[0x100:0x104] = bytes([0x00, 0xC3, 0x50, 0x01])
    rom[0x134:0x134 + 11] = b"GA MOTION  "
    rom[0x147] = 0x22  # MBC7 (accelerometer + EEPROM)
    rom[0x148] = 0x00
    rom[0x149] = 0x00
    p = _sm83([
        0x31, 0xFE, 0xDF,
        0x3E, 0x0A, 0xEA, 0x00, 0x00,        # enable 1
        0x3E, 0x40, 0xEA, 0x00, 0x40,        # enable 2
        ("L", "loop"),
        0x3E, 0x55, 0xEA, 0x00, 0xA0,        # latch
        0x3E, 0xAA, 0xEA, 0x10, 0xA0,
        0xFA, 0x20, 0xA0, 0xEA, 0x04, 0xC0,
        0xFA, 0x30, 0xA0, 0xEA, 0x05, 0xC0,
        0xFA, 0x40, 0xA0, 0xEA, 0x06, 0xC0,
        0xFA, 0x50, 0xA0, 0xEA, 0x07, 0xC0,
        0x21, 0x00, 0xC0, 0x34,              # passes += 1 (u8)
        ("jr", 0x18, "loop"),
    ])
    rom[0x150:0x150 + len(p)] = p
    x = 0
    for i in range(0x134, 0x14D):
        x = (x - rom[i] - 1) & 0xFF
    rom[0x14D] = x
    s = sum(rom) - rom[0x14E] - rom[0x14F]
    rom[0x14E] = (s >> 8) & 0xFF
    rom[0x14F] = s & 0xFF
    return bytes(rom)


if __name__ == "__main__":
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    for name, data in (("ga-test-gba.gba", gba_rom()), ("ga-test-gb.gb", gb_rom()), ("ga-test-gbc.gbc", gbc_rom()),
                       ("ga-test-gba-sram.gba", gba_sram_rom()), ("ga-test-gba-flash.gba", gba_flash_rom()),
                       ("ga-test-gb-save.gb", gb_save_rom()),
                       ("ga-test-gba-input.gba", gba_input_rom()), ("ga-test-gba-rewind.gba", gba_input_rom(True)), ("ga-test-gba-eeprom.gba", gba_eeprom_rom()), ("ga-test-gba-eeprom512.gba", gba_eeprom_rom(True)), ("ga-test-gba-avsync.gba", gba_avsync_rom()), ("ga-test-gba-phase.gba", gba_avsync_rom(True)), ("ga-test-gba-pattern.gba", gba_pattern_rom()), ("ga-test-gb-input.gb", gb_input_rom()),
                       ("ga-test-gbc-input.gbc", gbc_input_rom()),
                       ("ga-test-gba-motion.gba", gba_motion_rom()), ("ga-test-gb-mbc7.gb", gb_mbc7_rom())):
        with open(os.path.join(out, name), "wb") as f:
            f.write(data)
        print(name, len(data))
