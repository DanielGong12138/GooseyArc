/* SPDX-License-Identifier: GPL-3.0-only
 * Copyright (C) 2026 Little Goosey contributors
 * FC byte patches. Keep emulated ROM and the user's source file immutable. */

static int hex_byte(const char* s) {
    unsigned n = 0;
    for (unsigned i = 0; i < 2; ++i) {
        unsigned ch = (unsigned char)s[i];
        if (ch >= '0' && ch <= '9') ch -= '0';
        else if ((ch | 32) >= 'a' && (ch | 32) <= 'f') ch = (ch | 32) - 'a' + 10;
        else return -1;
        n = 16 * n + ch;
    }
    return (int)n;
}

static bool raw_code(const CartInfo* ci, const char* s, size_t n, FcCode* code) {
    if ((n != 7 && n != 10) || (s[4] != ':' && s[4] != ' ')) return false;
    int hi = hex_byte(s), lo = hex_byte(s + 2), value = hex_byte(s + n - 2);
    if (hi < 0 || lo < 0 || value < 0) return false;
    if (hi >= 0x20 && hi < 0x60) return false; /* I/O is never a writable cheat target. */
    if (hi >= 0x60 && hi < 0x80 && !ci->prgram_bytes) return false;
    code->addr = (uint16_t)(hi * 256 + lo);
    code->value = (uint8_t)value;
    if (n == 10) {
        int cc = hex_byte(s + 5);
        if (cc < 0 || s[7] != ':' || s[4] != ':') return false;
        code->conditional = true;
        code->compare = (uint8_t)cc;
    }
    return true;
}

static bool genie_code(const char* s, size_t n, FcCode* code) {
    static const char alphabet[] = "APZLGITYEOXUKSVN";
    unsigned d[8], k = 0;
    for (size_t i = 0; i < n; ++i) {
        char ch = s[i];
        if (ch == '-' && i && i + 1 < n && s[i - 1] != '-') continue;
        if (ch >= 'a' && ch <= 'z') ch -= 'a' - 'A';
        const char* symbol = strchr(alphabet, ch);
        if (k == 8 || !symbol) return false;
        d[k++] = (unsigned)(symbol - alphabet);
    }
    if (k != 6 && k != 8) return false;
    code->addr = (uint16_t)(0x8000 | ((d[3] & 7) << 12) | ((d[5] & 7) << 8) |
                            ((d[4] & 8) << 8) | ((d[2] & 7) << 4) |
                            ((d[1] & 8) << 4) | (d[4] & 7) | (d[3] & 8));
    code->value = (uint8_t)(((d[1] & 7) << 4) | ((d[0] & 8) << 4) | (d[0] & 7) | (d[k - 1] & 8));
    if (k == 8) {
        code->conditional = true;
        code->compare = (uint8_t)(((d[7] & 7) << 4) | ((d[6] & 8) << 4) | (d[6] & 7) | (d[5] & 8));
    }
    return true;
}

static const FcCode* lookup_code(const ga_core* c, unsigned id) {
    return &c->slots[(id - 1) / LINES].codes[(id - 1) % LINES];
}

/* Apply compare codes against the original byte in the selected bank, never
 * against another patch. Last matching line wins, including after switching. */
static u8 read_patch(void* user, u16 addr, u8 original) {
    const ga_core* c = user;
    for (unsigned i = c->by_addr[addr & 0x7fff]; i;) {
        const FcCode* code = lookup_code(c, i);
        if (!code->conditional || code->compare == original) return code->value;
        i = code->next;
    }
    return original;
}

static void apply_ram(ga_core* c) {
    C* cpu = &c->emu->s.c;
    for (unsigned i = c->ram_head; i;) {
        const FcCode* code = lookup_code(c, i);
        bool prg = code->addr >= 0x6000;
        uint8_t* p = prg ? &cpu->prg_ram[code->addr & 8191] : &cpu->ram[code->addr & 2047];
        if ((!code->conditional || code->compare == *p) && *p != code->value) {
            *p = code->value;
            if (prg) c->emu->s.m.prg_ram_updated = true;
        }
        i = code->next;
    }
}

static void reindex(ga_core* c) {
    memset(c->by_addr, 0, sizeof(c->by_addr));
    bool has_rom = false;
    uint16_t* tail = &c->ram_head;
    for (unsigned i = 0; i < SLOTS; ++i) {
        FcSlot* slot = &c->slots[i];
        if (!slot->enabled) continue;
        for (unsigned j = 0; j < slot->count; ++j) {
            uint16_t id = (uint16_t)(1 + i * LINES + j);
            FcCode* code = &slot->codes[j];
            if (code->addr >= 0x8000) {
                uint16_t* head = &c->by_addr[code->addr & 0x7fff];
                code->next = *head;
                *head = id;
                has_rom = true;
            } else {
                *tail = id;
                tail = &code->next;
            }
        }
    }
    *tail = 0;
    if (c->emu) {
        c->emu->rom_filter = has_rom ? read_patch : NULL;
        c->emu->rom_filter_user = has_rom ? c : NULL;
    }
}

static int cheat_set(ga_core* c, uint32_t i, int enabled, const char* code, uint32_t fmt) {
    if (!c || !c->emu) return GA_ERR_STATE;
    if (i >= SLOTS) return GA_ERR_INVALID;
    bool check = (fmt & CHECK_ONLY) != 0;
    fmt &= ~CHECK_ONLY;
    FcSlot slot = {0};
    if (code) {
        if (fmt != FC_GAME_GENIE && fmt != FC_RAW) return GA_ERR_UNSUPPORTED;
        slot.enabled = enabled != 0;
        while (*code) {
            code += strspn(code, "\r\n \t");
            if (!*code) break;
            const char* end = code + strcspn(code, "\r\n");
            size_t n = (size_t)(end - code);
            while (n && (code[n - 1] == ' ' || code[n - 1] == '\t')) --n;
            if (slot.count >= LINES) return GA_ERR_INVALID;
            FcCode* parsed = &slot.codes[slot.count++];
            if (!(fmt == FC_GAME_GENIE ? genie_code(code, n, parsed)
                                       : raw_code(&c->emu->ci, code, n, parsed)))
                return GA_ERR_INVALID;
            code = end;
        }
        if (!slot.count) return GA_ERR_INVALID;
    }
    if (check) return code ? GA_OK : GA_ERR_INVALID;
    c->slots[i] = slot;
    reindex(c);
    return GA_OK;
}

static void cheat_clear(ga_core* c) {
    if (!c) return;
    memset(c->slots, 0, sizeof(c->slots));
    reindex(c);
}
