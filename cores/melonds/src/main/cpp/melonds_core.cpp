// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 Little Goosey contributors
//
// GooseyArc core adapter for melonDS 1.1 (third_party/melonds, GPL-3.0-or-later; S2-patched, see
// GOOSEYARC_MODIFICATIONS.md). Implements every field of the formal core ABI (engine/abi/include/ga_core.h) on the
// public melonDS classes. Nintendo DS mode only: constructs melonDS::NDS, never melonDS::DSi; DSi-only cartridges
// (header unit code 0x03) are refused. Interpreter only (no JIT), software renderer, FreeBIOS + generated firmware
// (no BIOS or firmware file is ever read), direct boot. Design: docs/dev-log/acceleration/melonds-n3/
// FORMAL_INTERFACE_GAP.md §4; D-133 report docs/dev-log/d133/MELONDS_D133_REPORT.md.
//
// Rules kept here:
//  - no C++ exception crosses the C ABI: every entry catches everything and returns an error code;
//  - no mutable global state: every Platform callback finds its instance through melonDS' userdata pointer; several
//    instances may exist (each call sets melonDS::NDS::Current, destroy clears it);
//  - no file access, no thread (the software renderer runs unthreaded), no signal handler (no JIT);
//  - pointers handed to callbacks / returned by save_ram_data stay valid only as documented in ga_core.h / §4.8.

#include "ga_core.h"
#include "ga_rom_fd.h"

#include <android/log.h>

#include <algorithm>
#include <charconv>
#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <functional>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <thread>
#include <vector>

#include "Args.h"
#include "NDS.h"
#include "NDSCart.h"
#include "NDS_Header.h"
#include "Platform.h"
#include "SPU.h"
#include "Savestate.h"

namespace {

constexpr uint32_t kW = 256;
constexpr uint32_t kH = 192;
constexpr double kFps = 33513982.0 / 560190.0;   // ARM7 clock / cycles per frame (src/NDS.cpp RunFrame): ~59.8261
constexpr double kSampleRate = 48000.0;          // SPU output rate (blip-buf resampled), same as the mGBA adapter

const ga_core_info kInfo = {
    GA_CORE_ABI_VERSION,
    "melonds",
    "melonDS",
    "1.1 (GooseyArc S2, DS mode, interpreter)",
    "GPL-3.0-or-later",
    GA_PLATFORM_NDS,
    // Only what is implemented AND covered by MelonDsCoreTest / MelonDsSaveTest (G-IF-6). memory_read works (main
    // RAM, save memory) but is not declared: NDS has no memory search (NDS_SPEC), so the host must not offer one.
    GA_CAP_SAVESTATE | GA_CAP_SAVE_RAM | GA_CAP_FORCE_FLUSH | GA_CAP_MULTI_SCREEN | GA_CAP_TOUCH |
        GA_CAP_MICROPHONE | GA_CAP_LID | GA_CAP_CHEATS,
    0,
};

}  // namespace

namespace { struct DsLink; }
// Bounded subset of DS Action Replay. Execute once at a frame boundary even for
// homebrew without an ARM7 VBlank handler. No offset, loops, IO writes or jumps.
struct DsCode { uint32_t op, addr, value; };
struct DsProgram { bool enabled=false; std::vector<DsCode> lines; };
static bool ds_hex(const char*& p, uint32_t& value) {
    value=0;
    for (unsigned i=0; i<8; ++i) {
        const char ch=*p++;
        unsigned n;
        if (ch>='0' && ch<='9') n=ch-'0';
        else if (ch>='A' && ch<='F') n=ch-'A'+10;
        else if (ch>='a' && ch<='f') n=ch-'a'+10;
        else return false;
        value=(value<<4)|n;
    }
    return true;
}
static bool parse_ds_program(const char* p, DsProgram& program) {
    int depth=0;
    bool write=false;
    while (*p) {
        uint32_t a, b;
        if (program.lines.size()>=128 || !ds_hex(p,a) || *p++!=' ' || !ds_hex(p,b)) return false;
        if (*p && *p++!='\n') return false;
        const uint32_t op=a>>28, addr=a&0x0fffffff;
        if (a==0xd0000000 || a==0xd2000000) {
            if (b) return false;
            if (a==0xd2000000) depth=0;
            else if (--depth<0) return false;
        } else {
            if (op>10 || (op==1 && b>65535) || (op==2 && b>255)) return false;
            const uint32_t width=op==2?1:(op==1 || op>=7?2:4);
            const bool keys=op>=7 && (addr==0x04000130 || addr==0x04000136);
            if (!keys && (addr<0x02000000 || addr>0x02400000-width || addr%width)) return false;
            if (op<=2) write=true;
            else if (++depth>16) return false;
        }
        program.lines.push_back({op,addr,b});
    }
    return write && depth==0;
}
static void run_ds_program(melonDS::NDS& nds, const DsProgram& program) {
    bool active[17]={true};
    int depth=0;
    for (const auto& line:program.lines) {
        const auto op=line.op, a=line.addr, b=line.value;
        if (op==13) {
            depth=a?0:depth-1;
        } else if (op>=3) {
            bool pass=false;
            if (active[depth]) {
                const auto ram=op>=7?(nds.ARM7Read16(a)&~(b>>16)):nds.ARM7Read32(a);
                const auto val=op>=7?(b&0xffff):b;
                switch ((op-3)%4) {
                    case 0: pass=val>ram; break;
                    case 1: pass=val<ram; break;
                    case 2: pass=val==ram; break;
                    default: pass=val!=ram;
                }
            }
            active[++depth]=pass;
        } else if (active[depth]) {
            if (op==0) nds.ARM7Write32(a,b);
            else if (op==1) nds.ARM7Write16(a,static_cast<uint16_t>(b));
            else nds.ARM7Write8(a,static_cast<uint8_t>(b));
        }
    }
}

struct ga_core {
    std::vector<DsProgram> cheats;
    DsLink* local_link = nullptr;
    ga_callbacks cb{};
    std::unique_ptr<melonDS::NDS> nds;
    bool loaded = false;
    bool stopped = false;          // the emulated console stopped itself (Platform::SignalStop)
    bool stop_failed = false;      // abnormal guest stop, latched until a successful boot
    bool save_dirty = false;       // set by Platform::WriteNDSSave
    bool host_motion = false;      // GA_OPT_HOST_MOTION seen (no motion is read: NDS has no motion sensor)
    // Live mono PCM is transient input, never a saved recording. Accessed only by the core thread.
    static constexpr size_t mic_capacity = 2048;
    int16_t mic_pcm[mic_capacity]{};
    size_t mic_pos = 0;
    size_t mic_count = 0;
    uint32_t mic_phase = 0;
    uint32_t noise = 0x1234567u;   // deterministic blow-noise generator for mic_blow
    bool mic_blow = false;
    uint64_t frames = 0;           // frames run since load (state-size cache key)
    std::vector<uint32_t> screen[2];
    std::vector<int16_t> audio;
    bool host_bgrx = false;
    unsigned video_skip = 0;       // host-only frames remaining before the next two-screen transfer
    // state_size serialises once; the following state_save of the same frame copies that result (one serialisation per
    // snapshot instead of two). Cleared whenever the emulated state may have changed.
    std::unique_ptr<melonDS::Savestate> pending;
    uint64_t pending_frame = ~0ull;
    // Buffer size for the next serialisation: the last state's length plus room, so the growable buffer is not
    // reallocated (and upstream does not log a warning) on every save (a DS-mode state is about 19 MB).
    uint32_t state_hint = 24u * 1024 * 1024;
    // D-133 round 2: length of the last serialisation of this game (0 = unknown). With it, state_size answers without
    // serialising and state_save serialises straight into the host's buffer: one serialisation per snapshot instead
    // of serialise + 19 MB copy, and no 24 MB temporary buffer.
    uint32_t known_len = 0;
};

namespace {

void set_current(ga_core* c) {
    if (c && c->nds) melonDS::NDS::Current = c->nds.get();
}

void drop_pending(ga_core* c) {
    c->pending.reset();
    c->pending_frame = ~0ull;
}

// melonDS BGRA (0xAARRGGBB as u32) -> GooseyArc RGBA8888 in memory order R, G, B, A (u32 0xAABBGGRR), opaque.
void convert(const uint32_t* src, uint32_t* dst) {
    for (uint32_t i = 0; i < kW * kH; ++i) {
        const uint32_t p = src[i];
        dst[i] = 0xFF000000u | ((p & 0xFFu) << 16) | (p & 0xFF00u) | ((p >> 16) & 0xFFu);
    }
}

void emit_video(ga_core* c) {
    if (c->video_skip) { --c->video_skip; return; }
    if (!c->cb.video) return;
    melonDS::GPU& gpu = c->nds->GPU;
    const int front = gpu.FrontBuffer;
    for (uint32_t s = 0; s < 2; ++s) {
        const uint32_t* fb = gpu.Framebuffer[front][s].get();
        if (!fb) continue;
        // The Android host consumes the display buffer synchronously. Older consumers still get RGBA.
        if (!c->host_bgrx) convert(fb, c->screen[s].data());
        ga_video_frame f{c->host_bgrx ? fb : c->screen[s].data(), kW, kH, kW * 4,
                         c->host_bgrx ? GA_PIXEL_BGRX8888 : GA_PIXEL_RGBA8888, s};
        c->cb.video(c->cb.user, &f);
    }
}

void emit_audio(ga_core* c) {
    melonDS::SPU& spu = c->nds->SPU;
    const int chunk = static_cast<int>(c->audio.size() / 2);
    for (int guard = 0; guard < 64; ++guard) {
        const int n = spu.ReadOutput(c->audio.data(), chunk);
        if (n <= 0) break;
        if (c->cb.audio) c->cb.audio(c->cb.user, c->audio.data(), static_cast<size_t>(n));
        if (n < chunk) break;
    }
}

void boot(ga_core* c) {
    c->video_skip = 0;
    c->nds->Reset();
    if (c->nds->NeedsDirectBoot()) c->nds->SetupDirectBoot("game.nds");
    c->nds->Start();
    c->stopped = false;
    c->stop_failed = false;
    c->mic_count = c->mic_pos = c->mic_phase = 0;
}

// ---- ABI entries ------------------------------------------------------------------------------------------------

const ga_core_info* md_info(void) { return &kInfo; }

ga_core* md_create(const ga_callbacks* cb) {
    try {
        auto c = std::make_unique<ga_core>();
        if (cb) c->cb = *cb;
        c->screen[0].assign(kW * kH, 0xFF000000u);
        c->screen[1].assign(kW * kH, 0xFF000000u);
        c->audio.assign(2 * 1024, 0);
        melonDS::NDSArgs args;               // FreeBIOS (built in), generated firmware, software 3D renderer
        args.JIT = std::nullopt;             // no JIT (also never compiled in)
        args.GDB = std::nullopt;
        args.OutputSampleRate = kSampleRate;
        c->nds = std::make_unique<melonDS::NDS>(std::move(args), c.get());  // ConsoleType 0 = DS. Never melonDS::DSi.
        if (c->nds->ConsoleType != 0) return nullptr;
        return c.release();
    } catch (...) {
        return nullptr;
    }
}

void md_unload_game(ga_core* c);

void md_destroy(ga_core* c) {
    if (!c) return;
    try {
        md_unload_game(c);
    } catch (...) {
    }
    try {
        if (c->nds && melonDS::NDS::Current == c->nds.get()) melonDS::NDS::Current = nullptr;
        c->nds.reset();
    } catch (...) {
    }
    delete c;
}

// Validate against the original extent before ParseROM pads it, and before replacing a live cart.
// SetupDirectBoot reads aligned words and Checksum also reads the optional enhanced binaries.
int md_check_rom(const melonDS::NDSHeader& h, size_t size) {
    if (h.UnitCode == 3 || h.IsDSiWare()) return GA_ERR_UNSUPPORTED;
    if (h.UnitCode != 0 && h.UnitCode != 2) return GA_ERR_INVALID;
    // Retail carts need a bank starting at 0x8000 after power-of-two padding.
    // Compact homebrew uses a different cart implementation.
    if (size <= 0x8000 && !h.IsHomebrew()) return GA_ERR_INVALID;
    const auto fits = [size](uint32_t start, uint32_t length) {
        return start < size && length <= size - start;
    };
    const auto executable = [fits](uint32_t start, uint32_t length) {
        // Small homebrew may place code directly after the legacy 512-byte header.
        return start >= 0x200 && !(start & 3) && length && fits(start, length);
    };
    if (!executable(h.ARM9ROMOffset, h.ARM9Size) || !executable(h.ARM7ROMOffset, h.ARM7Size))
        return GA_ERR_INVALID;
    // SetCart and DecryptSecureArea touch a full 2 KiB here regardless of declared ARM9Size.
    if (h.ARM9ROMOffset >= 0x4000 && h.ARM9ROMOffset < 0x8000 && !fits(h.ARM9ROMOffset, 0x800))
        return GA_ERR_INVALID;
    if (h.IsDSi() && (!fits(h.DSiARM9iROMOffset, h.DSiARM9iSize) ||
                      !fits(h.DSiARM7iROMOffset, h.DSiARM7iSize))) return GA_ERR_INVALID;
    return GA_OK;
}

// melonDS rounds to a power of two. Allocate that final buffer once, especially
// for a trimmed 1 GiB cart, instead of retaining the original during padding.
constexpr size_t md_capacity(size_t size) {
    size_t capacity = 1;
    while (capacity < size) capacity <<= 1;
    return capacity;
}
static_assert(md_capacity((512u << 20) + 1) == GA_ROM_MAX_BYTES);
static_assert(md_capacity(512u << 20) == (512u << 20));

int md_install_rom(ga_core* c, const uint8_t* data, size_t size, std::unique_ptr<uint8_t[]> owned) {
    if (!c || !c->nds || !data || size < sizeof(melonDS::NDSHeader) || size > GA_ROM_MAX_BYTES)
        return GA_ERR_INVALID;
    melonDS::NDSHeader header;
    std::memcpy(&header, data, sizeof(header));
    const int result = md_check_rom(header, size);
    if (result != GA_OK) return result;
    try {
        const auto capacity = md_capacity(size);
        if (!owned) {
            owned.reset(new (std::nothrow) uint8_t[capacity]);
            if (!owned) return GA_ERR_NOMEM;
            std::memcpy(owned.get(), data, size);
        }
        if (size < capacity) std::memset(owned.get() + size, 0, capacity - size);
        set_current(c);
        auto cart = melonDS::NDSCart::ParseROM(std::move(owned), static_cast<uint32_t>(capacity), c, std::nullopt);
        if (!cart) return GA_ERR_INVALID;
        if (c->loaded) md_unload_game(c);
        set_current(c);
        c->nds->SetNDSCart(std::move(cart));
        c->save_dirty = false;
        boot(c);
        c->loaded = true;
        c->frames = 0;
        c->known_len = 0;
        drop_pending(c);
        c->save_dirty = false;
        return GA_OK;
    } catch (const std::bad_alloc&) {
        return GA_ERR_NOMEM;
    } catch (...) {
        return GA_ERR_INVALID;
    }
}

int md_load_game(ga_core* c, const uint8_t* data, size_t size) {
    return md_install_rom(c, data, size, nullptr);
}

int md_load_checked_fd(ga_core* c, int fd, uint64_t bytes, ga_check_image_fn verify, void* user) {
    if (!c || bytes < sizeof(melonDS::NDSHeader) || ga_check_rom_fd(fd, bytes) != GA_OK)
        return GA_ERR_INVALID;
    const auto size = static_cast<size_t>(bytes);
    // Reject damaged or unsupported images before reserving up to 1 GiB. A provider may
    // change the file, so md_install_rom still checks the final in-memory header too.
    melonDS::NDSHeader header;
    for (size_t pos = 0; pos < sizeof(header);) {
        const auto n = pread(fd, reinterpret_cast<uint8_t*>(&header) + pos,
                             sizeof(header) - pos, static_cast<off_t>(pos));
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return GA_ERR_IO;
        pos += static_cast<size_t>(n);
    }
    const int check = md_check_rom(header, size);
    if (check != GA_OK) return check;
    std::unique_ptr<uint8_t[]> owned(new (std::nothrow) uint8_t[md_capacity(size)]);
    if (!owned) return GA_ERR_NOMEM;
    int result = ga_read_rom_fd(fd, owned.get(), size);
    if (result != GA_OK) return result;
    if (verify && (result = verify(user, owned.get(), size)) != GA_OK) return result;
    const auto* data = owned.get();
    return md_install_rom(c, data, size, std::move(owned));
}

int md_load_game_fd(ga_core* c, int fd, uint64_t bytes) {
    return md_load_checked_fd(c, fd, bytes, nullptr, nullptr);
}

void md_unload_game(ga_core* c) {
    if (!c || !c->nds || !c->loaded) return;
    try {
        set_current(c);
        c->nds->Stop();
        c->nds->EjectCart();
    } catch (...) {
    }
    c->cheats.clear();
    c->loaded = false;
    c->known_len = 0;
    c->save_dirty = false;
    drop_pending(c);
}

void md_reset(ga_core* c) {
    if (!c || !c->loaded) return;
    drop_pending(c);
    try {
        set_current(c);
        boot(c);           // cartridge (and its save memory) stays inserted
        c->frames = 0;
    } catch (...) {
        c->stop_failed = true;
    }
}

void md_get_av_info(ga_core* c, ga_av_info* out) {
    if (!out) return;
    // Only up to the pre-D-126 size: sensors may be written only after GA_OPT_HOST_MOTION (ga_core.h); NDS has none.
    std::memset(out, 0, offsetof(ga_av_info, sensors));
    out->width = kW;           // one screen
    out->height = kH;
    out->screens = 2;          // video callback: screen 0 = top, 1 = bottom
    out->fps = kFps;
    out->sample_rate = kSampleRate;
    if (c && c->host_motion) out->sensors = 0;
}

int md_run_frame(ga_core* c, const ga_input_state* in) {
    if (!c || !c->nds || !c->loaded || c->stop_failed) return GA_ERR_STATE;
    try {
        set_current(c);
        melonDS::NDS& nds = *c->nds;
        const uint32_t buttons = in ? in->buttons : 0;
        nds.SetKeyMask(~buttons & 0xFFFu);   // GA_BTN_* bit order equals KEYINPUT (A..L) + X, Y; low active
        if (in && in->touch_down) {
            const int x = std::clamp<int>(in->touch_x, 0, 255), y = std::clamp<int>(in->touch_y, 0, 191);
            nds.TouchScreen(static_cast<uint16_t>(x), static_cast<uint16_t>(y));
        } else {
            nds.ReleaseScreen();
        }
        // Compare the core's actual hinge after a state restore/reset. Only an opening edge raises IRQ 22.
        const bool lid = in && in->lid_closed;
        if (lid != nds.IsLidClosed()) nds.SetLidClosed(lid);
        c->mic_blow = in && in->mic_blow;
        nds.RunFrame();
        drop_pending(c);
        // RunFrame still returns a scanline count after a fatal guest stop.
        // Do not publish the cleared framebuffer or a resume point from it.
        if (c->stop_failed) return GA_ERR_STATE;
        for (const auto& program:c->cheats) if (program.enabled) run_ds_program(nds,program);
        ++c->frames;
        emit_video(c);
        emit_audio(c);
        return GA_OK;
    } catch (const std::bad_alloc&) {
        return GA_ERR_NOMEM;
    } catch (...) {
        return GA_ERR_STATE;
    }
}

size_t md_state_size(ga_core* c) {
    if (!c || !c->loaded || c->stop_failed) return 0;
    try {
        set_current(c);
        if (c->pending && c->pending_frame == c->frames) return c->pending->Length();
        // 64 KiB room: a state that grows a little still fits the host's buffer (state_load accepts the zero padding)
        if (c->known_len) return static_cast<size_t>(c->known_len) + (64u << 10);
        auto st = std::make_unique<melonDS::Savestate>(c->state_hint);
        if (st->Error) return 0;
        if (!c->nds->DoSavestate(st.get()) || st->Error) return 0;
        st->Finish();
        if (st->Error) return 0;
        c->pending = std::move(st);
        c->pending_frame = c->frames;
        if (c->pending->Length() + (1u << 20) > c->state_hint) c->state_hint = c->pending->Length() + (4u << 20);
        c->known_len = c->pending->Length();
        return c->pending->Length();
    } catch (...) {
        drop_pending(c);
        return 0;
    }
}

int md_state_save(ga_core* c, void* buffer, size_t size) {
    if (!c || !c->loaded || c->stop_failed) return GA_ERR_STATE;
    if (!buffer) return GA_ERR_INVALID;
    try {
        set_current(c);
        if (!(c->pending && c->pending_frame == c->frames) && c->known_len && size <= 0xFFFFFFFFull) {
            // straight into the host's buffer; Error = it did not fit (the state grew): fall back below
            melonDS::Savestate st(buffer, static_cast<uint32_t>(size), true);
            if (!st.Error && c->nds->DoSavestate(&st) && !st.Error) {
                st.Finish();
                if (!st.Error) {
                    const uint32_t len = st.Length();
                    c->known_len = len;
                    if (size > len) std::memset(static_cast<uint8_t*>(buffer) + len, 0, size - len);
                    return GA_OK;
                }
            }
            c->known_len = 0; // learn the new length with a growable buffer
        }
        const size_t need = md_state_size(c);
        if (need == 0 || !c->pending) return GA_ERR_IO;
        if (size < need) return GA_ERR_INVALID;
        std::memcpy(buffer, c->pending->Buffer(), need);
        if (size > need) std::memset(static_cast<uint8_t*>(buffer) + need, 0, size - need);
        drop_pending(c); // the host has its copy; do not keep ~24 MB per core until the next frame
        return GA_OK;
    } catch (...) {
        return GA_ERR_IO;
    }
}

bool load_from(ga_core* c, const void* buffer, uint32_t len) {
    melonDS::Savestate st(const_cast<void*>(buffer), len, false);
    if (st.Error) return false;
    if (!c->nds->DoSavestate(&st)) return false;
    return !st.Error;
}

// Both the interpreter and isolated worker can restore MELN snapshots. Check the full
// section chain before the decoder touches the running guest: FindSection advances
// by the stored length, so an unfinished section must never reach it. The host can
// pad the buffer after the declared length (state_size reserves extra room).
struct CartSections {
    const uint8_t* slot = nullptr;
    const uint8_t* cart = nullptr;
    uint32_t slot_size = 0;
    uint32_t cart_size = 0;
};

uint32_t state_word(const uint8_t* p) {
    uint32_t v;
    std::memcpy(&v, p, sizeof(v));
    return v;
}

bool valid_state_sections(const uint8_t* data, uint32_t len, CartSections& out) {
    constexpr uint32_t header = 16;
    if (len < 2 * header || std::memcmp(data, "MELN", 4) != 0) return false;
    const uint32_t version = state_word(data + 4);
    if ((version & 0xffffu) != SAVESTATE_MAJOR || (version >> 16) > SAVESTATE_MINOR) return false;
    for (uint32_t pos = header; pos < len;) {
        const uint32_t remaining = len - pos;
        if (remaining < header) return false;
        const uint32_t section = state_word(data + pos + 4);
        if (section < header || section > remaining) return false;
        if (std::memcmp(data + pos, "NDSC", 4) == 0) {
            if (out.slot || section < header + 8) return false;
            out.slot = data + pos;
            out.slot_size = section;
        } else if (std::memcmp(data + pos, "NDCS", 4) == 0) {
            if (out.cart || section < header + 12) return false;
            out.cart = data + pos;
            out.cart_size = section;
        }
        pos += section;
    }
    return out.slot && out.cart;
}

// MELN v13 NDSCartSlot ends in type + checksum. The upstream decoder silently
// skips a mismatched cart after loading the rest of RAM. CartRetail also trusts
// an embedded SRAM size before allocating, so check it before any guest mutation.
bool same_cart(const CartSections& from, const CartSections& live, uint32_t save_size) {
    if (from.slot_size != live.slot_size || from.cart_size != live.cart_size) return false;
    const auto id = from.slot + from.slot_size - 8;
    if (std::memcmp(id, live.slot + live.slot_size - 8, 8) != 0) return false;
    switch (state_word(id)) {
        case melonDS::NDSCart::Retail:
        case melonDS::NDSCart::RetailNAND:
        case melonDS::NDSCart::RetailIR:
        case melonDS::NDSCart::RetailBT:
            // Section header, common fields, size, SRAM, then six SPI bytes.
            return from.cart_size >= 38 && save_size <= from.cart_size - 38 &&
                   state_word(from.cart + 28) == save_size;
        default:
            return save_size == 0;
    }
}

int md_state_load(ga_core* c, const void* buffer, size_t size) {
    if (!c || !c->loaded || c->stop_failed) return GA_ERR_STATE;
    if (!buffer || size < 16 || size > 0xFFFFFFFFull) return GA_ERR_INVALID;
    try {
        set_current(c);
        // The state's own length (header offset 8); a larger host buffer is accepted (zero padding after it).
        const auto data = static_cast<const uint8_t*>(buffer);
        const uint32_t len = state_word(data + 8);
        CartSections from, live;
        if (len > size || !valid_state_sections(data, len, from))
            return GA_ERR_INVALID;
        // Snapshot first: a state that fails half-way (or changes the cartridge's save size) must leave the running
        // game exactly as it was, save memory included.
        const uint32_t save_len_before = c->nds->GetNDSSaveLength();
        std::unique_ptr<melonDS::Savestate> fallback;
        auto* snap = c->pending.get();
        if (!snap || c->pending_frame != c->frames) {
            fallback = std::make_unique<melonDS::Savestate>(c->state_hint);
            snap = fallback.get();
            if (snap->Error || !c->nds->DoSavestate(snap) || snap->Error) return GA_ERR_NOMEM;
            snap->Finish();
        }
        if (snap->Error || !valid_state_sections(static_cast<const uint8_t*>(snap->Buffer()), snap->Length(), live))
            return GA_ERR_STATE;
        if (!same_cart(from, live, save_len_before)) return GA_ERR_INVALID;
        const bool was_dirty = c->save_dirty;
        const bool ok = load_from(c, buffer, len) && c->nds->GetNDSSaveLength() == save_len_before;
        if (!ok) {
            const bool back = load_from(c, snap->Buffer(), snap->Length());
            c->save_dirty = was_dirty;
            drop_pending(c);
            return back ? GA_ERR_INVALID : GA_ERR_STATE;
        }
        // Upstream stores CPUStop but does not serialize KeyInput. Restore the physical closed edge
        // for a sleeping snapshot so the next open input can raise the wake interrupt.
        if ((c->nds->CPUStop & melonDS::CPUStop_Sleep) != 0) c->nds->SetLidClosed(true);
        // WriteNDSSave fires even when rewinding within the same in-game save.
        // Keep outstanding writes, but do not repeatedly rewrite unchanged EEPROM.
        c->save_dirty = was_dirty || (save_len_before &&
            std::memcmp(live.cart + 32, c->nds->GetNDSSave(), save_len_before) != 0);
        c->video_skip = 0;
        drop_pending(c);
        return GA_OK;
    } catch (const std::bad_alloc&) {
        return GA_ERR_NOMEM;
    } catch (...) {
        return GA_ERR_STATE;
    }
}

size_t md_save_ram_size(ga_core* c) {
    if (!c || !c->loaded) return 0;
    try { return c->nds->GetNDSSaveLength(); } catch (...) { return 0; }
}

const uint8_t* md_save_ram_data(ga_core* c) {
    if (!c || !c->loaded) return nullptr;
    try {
        const uint32_t n = c->nds->GetNDSSaveLength();
        const uint8_t* p = c->nds->GetNDSSave();
        if (n == 0 || !p) return nullptr;
        // The cart owns SRAM until the next core call. JNI completes its snapshot on this
        // same thread before the game resumes. No cart pointer escapes to the disk writer.
        return p;
    } catch (...) {
        return nullptr;
    }
}

int md_save_ram_dirty(ga_core* c) { return (c && c->loaded && c->save_dirty) ? 1 : 0; }

void md_save_ram_mark_clean(ga_core* c) {
    if (c) c->save_dirty = false;
}

int md_save_ram_load(ga_core* c, const uint8_t* data, size_t size) {
    if (!c || !c->loaded) return GA_ERR_STATE;
    if (!data) return GA_ERR_INVALID;
    try {
        set_current(c);
        const uint32_t n = c->nds->GetNDSSaveLength();
        if (n == 0) return GA_ERR_UNSUPPORTED;
        if (size != n) return GA_ERR_INVALID;     // a SAV of another size is never loaded half (host keeps the file)
        c->nds->SetNDSSave(data, static_cast<uint32_t>(size));
        c->save_dirty = false;                    // what was just loaded is what is on disk
        drop_pending(c);
        return GA_OK;
    } catch (...) {
        return GA_ERR_STATE;
    }
}

// melonDS writes the cartridge save memory synchronously (WriteNDSSave is called inside the emulated write): nothing
// is pending inside the core, so a flush only has to confirm. The host then collects save_ram_data and writes the file.
int md_flush_save(ga_core* c) { return (c && c->loaded) ? GA_OK : GA_ERR_STATE; }

int md_cheat_set(ga_core* c, uint32_t i, int enabled, const char* text, uint32_t format) {
    if (!c || !c->loaded) return GA_ERR_STATE;
    const bool check = (format & 0x100u) != 0;
    if (i>=64 || (check && !text)) return GA_ERR_INVALID;
    if (!text) {
        if (i<c->cheats.size()) c->cheats[i]=DsProgram{};
        return GA_OK;
    }
    if ((format & ~0x100u)!=3) return GA_ERR_UNSUPPORTED;
    try {
        DsProgram program;
        if (!parse_ds_program(text,program)) return GA_ERR_INVALID;
        if (check) return GA_OK;
        program.enabled=enabled!=0;
        if (i>=c->cheats.size()) c->cheats.resize(i+1);
        c->cheats[i]=std::move(program);
        return GA_OK;
    } catch (const std::bad_alloc&) { return GA_ERR_NOMEM; }
}
void md_cheat_clear(ga_core* c) { if (c) c->cheats.clear(); }

int md_memory_read(ga_core* c, uint32_t region, uint32_t offset, void* out, size_t length) {
    if (!c || !c->loaded) return GA_ERR_STATE;
    if (!out) return GA_ERR_INVALID;
    try {
        const uint8_t* base = nullptr;
        size_t total = 0;
        if (region == GA_MEM_WORK_RAM) {
            base = c->nds->MainRAM;
            total = static_cast<size_t>(c->nds->MainRAMMask) + 1;
        } else if (region == GA_MEM_SAVE_RAM) {
            base = c->nds->GetNDSSave();
            total = c->nds->GetNDSSaveLength();
        } else {
            return GA_ERR_UNSUPPORTED;
        }
        if (!base || offset > total || length > total - offset) return GA_ERR_INVALID;
        std::memcpy(out, base + offset, length);
        return GA_OK;
    } catch (...) {
        return GA_ERR_STATE;
    }
}

// 48 kHz PCM16 -> one sample per 704 ARM7 cycles. Drop the oldest on overflow, never block a frame.
int md_mic_input(ga_core* c, const int16_t* samples, size_t count) {
    if (!c || !c->loaded) return GA_ERR_STATE;
    if (count > ga_core::mic_capacity || (count && !samples)) return GA_ERR_INVALID;
    if (!count) {
        c->mic_count = c->mic_pos = c->mic_phase = 0;
        std::fill_n(c->mic_pcm, ga_core::mic_capacity, 0);
    }
    for (size_t i = 0; i < count; ++i) {
        c->mic_phase += 33513982u;
        if (c->mic_phase < 48000u * 704u) continue;
        c->mic_phase -= 48000u * 704u;
        if (c->mic_count == ga_core::mic_capacity) {
            c->mic_pos = (c->mic_pos + 1) % ga_core::mic_capacity;
            --c->mic_count;
        }
        c->mic_pcm[(c->mic_pos + c->mic_count) % ga_core::mic_capacity] = samples[i];
        ++c->mic_count;
    }
    return GA_OK;
}

int md_set_option(ga_core* c, const char* key, const char* value) {
    if (!c || !key || !value) return GA_ERR_INVALID;
    if (std::strcmp(key, "nds.videoBatch") == 0) {
        // One batch only. NDS, input, audio and save callbacks still run on every guest frame.
        c->video_skip = 0;
        unsigned count = 0;
        const auto* end = value + std::strlen(value);
        const auto parsed = std::from_chars(value, end, count);
        if (parsed.ec != std::errc() || parsed.ptr != end || !count || count > 16) return GA_ERR_INVALID;
        c->video_skip = count - 1;
        return GA_OK;
    }
    if (std::strcmp(key, GA_OPT_HOST_BGRX) == 0) {
        c->host_bgrx = std::strcmp(value, "1") == 0;
        return GA_OK;
    }
    if (std::strcmp(key, GA_OPT_HOST_MOTION) == 0) {
        c->host_motion = std::strcmp(value, "1") == 0;
        return GA_OK;
    }
    return GA_ERR_UNSUPPORTED;
}

const ga_core_api kApi = {
    GA_CORE_ABI_VERSION,
    md_info,
    md_create,
    md_destroy,
    md_load_game,
    md_unload_game,
    md_reset,
    md_get_av_info,
    md_run_frame,
    md_state_size,
    md_state_save,
    md_state_load,
    md_save_ram_size,
    md_save_ram_data,
    md_save_ram_dirty,
    md_save_ram_mark_clean,
    md_save_ram_load,
    md_flush_save,
    md_cheat_set,
    md_cheat_clear,
    md_memory_read,
    md_set_option,
};

ga_core* core_of(void* userdata) { return static_cast<ga_core*>(userdata); }

}  // namespace

extern "C" GA_EXPORT const ga_core_api* ga_core_get_api(void) { return &kApi; }

extern "C" GA_EXPORT int ga_core_load_checked_fd(ga_core* c, int fd, uint64_t bytes, ga_check_image_fn check, void* user) {
    return check ? md_load_checked_fd(c, fd, bytes, check, user) : GA_ERR_INVALID;
}

extern "C" GA_EXPORT const ga_core_api_v2* ga_core_query_api(uint32_t version, uint32_t size) {
    static const ga_core_api_v2 extension{ GA_V2_LAYOUT, &kApi, md_load_game_fd, md_mic_input, nullptr };
    return version == GA_CORE_ABI_V2 && size == sizeof(extension) ? &extension : nullptr;
}

#include "local_link.inc"

// ---- melonDS Platform layer (src/Platform.h) ----------------------------------------------------------------------
// No file system, no network, no camera, no add-ons, no dynamic libraries. Mutexes / semaphores are real (melonDS
// locks its audio buffer); no thread is ever created (unthreaded software renderer).

namespace melonDS {
namespace Platform {

struct Mutex { std::mutex m; };
struct Semaphore { std::mutex m; std::condition_variable cv; int count = 0; };

void SignalStop(StopReason reason, void* userdata) {
    if (auto* c = core_of(userdata)) {
        c->stopped = true;
        if (reason != StopReason::PowerOff && reason != StopReason::External)
            c->stop_failed = true;
    }
}

std::string GetLocalFilePath(const std::string& filename) { return filename; }
FileHandle* OpenFile(const std::string&, FileMode) { return nullptr; }
FileHandle* OpenLocalFile(const std::string&, FileMode) { return nullptr; }
bool FileExists(const std::string&) { return false; }
bool LocalFileExists(const std::string&) { return false; }
bool CheckFileWritable(const std::string&) { return false; }
bool CheckLocalFileWritable(const std::string&) { return false; }
#ifndef GA_DSI_DIAGNOSTIC
bool CloseFile(FileHandle*) { return true; }
bool IsEndOfFile(FileHandle*) { return true; }
bool FileReadLine(char*, int, FileHandle*) { return false; }
u64 FilePosition(FileHandle*) { return 0; }
bool FileSeek(FileHandle*, s64, FileSeekOrigin) { return false; }
void FileRewind(FileHandle*) {}
u64 FileRead(void*, u64, u64, FileHandle*) { return 0; }
bool FileFlush(FileHandle*) { return false; }
u64 FileWrite(const void*, u64, u64, FileHandle*) { return 0; }
u64 FileWriteFormatted(FileHandle*, const char*, ...) { return 0; }
u64 FileLength(FileHandle*) { return 0; }
#endif

void Log(LogLevel level, const char* fmt, ...) {
#ifdef GA_DSI_DIAGNOSTIC
    // System dumps may contain user or device identifiers. No upstream logs in the isolated harness.
    (void)level;
    (void)fmt;
#else
    if (level == LogLevel::Debug || level == LogLevel::Info) return;
    va_list ap;
    va_start(ap, fmt);
    __android_log_vprint(level == LogLevel::Error ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, "GaMelonDS", fmt, ap);
    va_end(ap);
#endif
}

Thread* Thread_Create(std::function<void()>) {
    Log(LogLevel::Error, "Thread_Create refused (GooseyArc runs melonDS unthreaded)\n");
    return nullptr;
}
void Thread_Free(Thread*) {}
void Thread_Wait(Thread*) {}

Semaphore* Semaphore_Create() { return new (std::nothrow) Semaphore(); }
void Semaphore_Free(Semaphore* s) { delete s; }
void Semaphore_Reset(Semaphore* s) {
    if (!s) return;
    std::lock_guard<std::mutex> l(s->m);
    s->count = 0;
}
void Semaphore_Wait(Semaphore* s) {
    if (!s) return;
    std::unique_lock<std::mutex> l(s->m);
    s->cv.wait(l, [s] { return s->count > 0; });
    --s->count;
}
bool Semaphore_TryWait(Semaphore* s, int timeout_ms) {
    if (!s) return false;
    std::unique_lock<std::mutex> l(s->m);
    if (!s->cv.wait_for(l, std::chrono::milliseconds(timeout_ms), [s] { return s->count > 0; })) return false;
    --s->count;
    return true;
}
void Semaphore_Post(Semaphore* s, int count) {
    if (!s) return;
    {
        std::lock_guard<std::mutex> l(s->m);
        s->count += count;
    }
    s->cv.notify_all();
}

Mutex* Mutex_Create() { return new (std::nothrow) Mutex(); }
void Mutex_Free(Mutex* m) { delete m; }
void Mutex_Lock(Mutex* m) { if (m) m->m.lock(); }
void Mutex_Unlock(Mutex* m) { if (m) m->m.unlock(); }
bool Mutex_TryLock(Mutex* m) { return m ? m->m.try_lock() : true; }

void Sleep(u64 usecs) { std::this_thread::sleep_for(std::chrono::microseconds(usecs)); }
u64 GetMSCount() {
    return static_cast<u64>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now().time_since_epoch()).count());
}
u64 GetUSCount() {
    return static_cast<u64>(std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now().time_since_epoch()).count());
}

// Called inside the emulated save write (and by SetNDSSave / a state load): only marks the instance dirty. The file is
// written by the host (GameSession SAV flow, atomic) from save_ram_data.
void WriteNDSSave(const u8*, u32, u32, u32, void* userdata) {
    if (auto* c = core_of(userdata)) c->save_dirty = true;
}
void WriteGBASave(const u8*, u32, u32, u32, void*) {}
void WriteFirmware(const Firmware&, u32, u32, void*) {}   // generated firmware, never persisted
void WriteDateTime(int, int, int, int, int, int, void*) {}

void MP_Begin(void*) {}
void MP_End(void*) {}
int MP_SendPacket(u8* data, int n, u64 stamp, void* user) {
    auto* core = core_of(user);
    if (!core || !core->local_link || !data || n < 36 || n > 2048) return 0;
    auto& p = *core->local_link;
    auto& queue = p.inbox[p.boards[0] == core ? 1 : 0];
    if (queue.count >= 8) return 0;
    auto& message = queue.frames[(queue.head + queue.count) % 8];
    ++queue.count;
    memcpy(message.data, data, n);
    message.length = n;
    message.timestamp = stamp;
    return n;
}
int MP_RecvPacket(u8* data, u64* stamp, void* user) {
    auto* core = core_of(user);
    if (!core || !core->local_link || !data || !stamp) return 0;
    auto& p = *core->local_link;
    auto& queue = p.inbox[p.boards[0] == core ? 0 : 1];
    if (!queue.count) return 0;
    auto& message = queue.frames[queue.head];
    queue.head = (queue.head + 1) % 8;
    --queue.count;
    memcpy(data, message.data, message.length);
    *stamp = message.timestamp;
    return message.length;
}
int MP_SendCmd(u8*, int, u64, void*) { return 0; }
int MP_SendReply(u8*, int, u64, u16, void*) { return 0; }
int MP_SendAck(u8*, int, u64, void*) { return 0; }
int MP_RecvHostPacket(u8*, u64*, void*) { return 0; }
u16 MP_RecvReplies(u8*, u64, u16, void*) { return 0; }

int Net_SendPacket(u8*, int, void*) { return 0; }
int Net_RecvPacket(u8*, void*) { return 0; }

void Camera_Start(int, void*) {}
void Camera_Stop(int, void*) {}
void Camera_CaptureFrame(int, u32*, int, int, bool, void*) {}

void Mic_Start(void*) {}
void Mic_Stop(void*) {}
// A simulated blow overrides live input. Without either source the DS AUX input is silent.
int Mic_ReadInput(s16* data, int maxlength, void* userdata) {
    auto* c = core_of(userdata);
    if (!data || maxlength <= 0) return 0;
    if (c && !c->mic_blow && c->mic_count) {
        const int n = std::min(maxlength, static_cast<int>(c->mic_count));
        for (int i = 0; i < n; ++i) {
            data[i] = c->mic_pcm[c->mic_pos];
            c->mic_pos = (c->mic_pos + 1) % ga_core::mic_capacity;
        }
        c->mic_count -= n;
        return n;
    }
    for (int i = 0; i < maxlength; ++i) {
        if (c && c->mic_blow) {
            c->noise = c->noise * 1103515245u + 12345u;
            data[i] = static_cast<s16>(static_cast<int32_t>((c->noise >> 16) & 0x3FFF) - 0x2000);
        } else {
            data[i] = 0;
        }
    }
    return maxlength;
}

AACDecoder* AAC_Init() { return nullptr; }
void AAC_DeInit(AACDecoder*) {}
bool AAC_Configure(AACDecoder*, int, int) { return false; }
bool AAC_DecodeFrame(AACDecoder*, const void*, int, void*, int) { return false; }

bool Addon_KeyDown(KeyType, void*) { return false; }
void Addon_RumbleStart(u32, void*) {}
void Addon_RumbleStop(void*) {}
float Addon_MotionQuery(MotionQueryType, void*) { return 0.0f; }

DynamicLibrary* DynamicLibrary_Load(const char*) { return nullptr; }
void DynamicLibrary_Unload(DynamicLibrary*) {}
void* DynamicLibrary_LoadFunction(DynamicLibrary*, const char*) { return nullptr; }

}  // namespace Platform
}  // namespace melonDS
