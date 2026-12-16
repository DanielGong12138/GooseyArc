// SPDX-License-Identifier: GPL-3.0-only
// Standalone C++17. Link ga_melonds. Pass the original tools/make_nds_test_rom.py fixture.
#include "ga_core.h"

#undef NDEBUG
#include <array>
#include <cassert>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iterator>
#include <vector>

using Image = std::vector<uint8_t>;

static uint32_t word(const uint8_t* p) {
    uint32_t v;
    std::memcpy(&v, p, sizeof(v));
    return v;
}

static size_t section(const Image& state, const char* name) {
    const size_t end = word(&state.at(8));
    assert(end <= state.size());
    for (size_t pos = 16; pos < end;) {
        assert(pos + 16 <= end);
        const auto n = word(&state.at(pos + 4));
        assert(n >= 16 && n <= end - pos);
        if (!std::memcmp(&state[pos], name, 4)) return pos;
        pos += n;
    }
    assert(false);
    return 0;
}

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    std::ifstream file(argv[1], std::ios::binary);
    Image rom(std::istreambuf_iterator<char>(file), {});
    assert(rom.size() == 0x40000 && !std::memcmp(rom.data(), "GA NDS TEST", 11));
    const auto* api = ga_core_get_api();
    int screens = 0;
    ga_callbacks cb{&screens, [](void* p, const ga_video_frame*) { ++*static_cast<int*>(p); }, nullptr};
    ga_core* c = api->create(&cb);
    assert(c);
    auto run = [&](int frames, uint32_t buttons = 0) {
        ga_input_state input{};
        input.buttons = buttons;
        while (frames-- > 0) assert(api->run_frame(c, &input) == GA_OK);
    };
    auto start = [&] {
        assert(api->load_game(c, rom.data(), rom.size()) == GA_OK);
        run(60);
    };
    auto press = [&] { run(2, GA_BTN_START); run(3); };
    auto progress = [&] {
        std::array<uint32_t, 11> v{};
        assert(api->memory_read(c, GA_MEM_WORK_RAM, 0x200100, v.data(), sizeof(v)) == GA_OK);
        assert(v[0] == 0x39544147);
        return v;
    };
    auto save = [&] {
        Image state(api->state_size(c));
        assert(!state.empty() && api->state_save(c, state.data(), state.size()) == GA_OK);
        return state;
    };
    auto load = [&](const Image& state) { return api->state_load(c, state.data(), state.size()); };
    auto eeprom = [&] {
        const auto bytes = api->save_ram_size(c);
        const auto p = api->save_ram_data(c);
        assert(bytes == 8192 && p);
        return Image(p, p + bytes);
    };
    start();
    press();
    const auto old = save();
    const auto oldRam = progress();
    const auto oldSave = eeprom();
    assert(oldRam[3] == 1 && api->save_ram_dirty(c));
    const size_t cart = section(old, "NDSC");
    const size_t end = cart + word(&old[cart + 4]);
    const size_t sram = section(old, "NDCS");
    assert(word(&old[sram + 28]) == oldSave.size());

    // A real different header produces a different cartridge checksum on identical CPU code.
    rom[7] ^= 1;
    start();
    press();
    press();
    press();
    const auto liveRam = progress();
    const auto liveSave = eeprom();
    assert(liveRam[3] == 3 && liveSave != oldSave);
    api->save_ram_mark_clean(c);
    assert(api->state_size(c) > 0); // keep a pending rollback snapshot
    const int result = load(old);
    std::printf("different cart restore=%d, live save counter=%u -> %u, EEPROM intact=%d\n",
                result, liveRam[3], progress()[3], eeprom() == liveSave);
    std::fflush(stdout);
    assert(result == GA_ERR_INVALID && liveRam == progress() && eeprom() == liveSave && !api->save_ram_dirty(c));

    rom[7] ^= 1;
    start();
    press();
    press();
    press();
    const auto before = progress();
    const auto bytes = eeprom();
    assert(before[3] == 3);
    assert(api->set_option(c, "nds.videoBatch", "3") == GA_OK);
    screens = 0;
    auto reject = [&](Image state) {
        const auto dirty = api->save_ram_dirty(c);
        assert(load(state) == GA_ERR_INVALID);
        assert(before == progress() && bytes == eeprom() && api->save_ram_dirty(c) == dirty);
    };
    auto damaged = old;
    damaged[end - 1] ^= 1;
    reject(damaged);
    api->save_ram_mark_clean(c);
    for (size_t pos : {end - 8, sram + 28, cart, sram, size_t{4}}) {
        damaged = old;
        damaged[pos] ^= 1;
        reject(damaged);
    }
    damaged = old;
    std::memcpy(&damaged[cart], "NDCS", 4);
    reject(damaged);
    damaged = old;
    damaged.resize(word(&old[8]) - 1);
    reject(damaged);
    run(2);
    assert(screens == 0);
    run(1);
    assert(screens == 2);
    auto padded = old;
    padded.resize(padded.size() + 65536);
    assert(load(padded) == GA_OK && progress() == oldRam && oldSave == eeprom() && api->save_ram_dirty(c));
    assert(load(old) == GA_OK && api->save_ram_dirty(c));
    api->save_ram_mark_clean(c);
    assert(load(old) == GA_OK && !api->save_ram_dirty(c));
    const char* guarded =
        "32202000 00000011\n42202000 0000000F\n72202000 00000011\n"
        "94000130 FFFE0000\n12202000 00000075\nD0000000 00000000\n"
        "22202002 00000055\nD2000000 00000000";
    assert(api->cheat_set(c, 0, 1, "02202000 00000010", 3) == GA_OK);
    assert(api->cheat_set(c, 0, 1, guarded, 0x103) == GA_OK);
    assert(api->cheat_set(c, 0, 1, "04000130 11223344", 0x103) == GA_ERR_INVALID);
    assert(api->cheat_set(c, 0, 1, nullptr, 0x103) == GA_ERR_INVALID);
    auto check = [&](uint32_t expected) {
        uint32_t v;
        assert(api->memory_read(c, GA_MEM_WORK_RAM, 0x202000, &v, sizeof(v)) == GA_OK && v == expected);
    };
    run(1);
    check(0x10); // check-only and rejected commands left the original slot untouched
    assert(api->cheat_set(c, 0, 1, guarded, 3) == GA_OK);
    run(1);
    check(0x550010); // key condition false, D0 restores its outer branch
    assert(api->cheat_set(c, 0, 1, "02202000 00000010", 3) == GA_OK);
    assert(api->cheat_set(c, 1, 1, guarded, 3) == GA_OK);
    run(1, GA_BTN_A);
    check(0x550075);
    api->cheat_clear(c);

    std::memcpy(rom.data() + 12, "####", 4);
    start();
    assert(!api->save_ram_size(c));
    const auto homebrew = save();
    run(3);
    assert(load(homebrew) == GA_OK);
    api->destroy(c);
    std::puts("PASS different cart, invalid sections, save length, dirty preservation, video batch, padded slots, AR dry-run, homebrew");
}
