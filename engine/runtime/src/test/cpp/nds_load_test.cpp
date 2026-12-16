// SPDX-License-Identifier: GPL-3.0-only
// Standalone C++17 test. Link with ga_melonds and core_loader.cpp using the
// runtime include paths. The fixture is produced by tools/make_nds_test_rom.py.
#include "../../main/cpp/jni_bridge.cpp"  // Inspect the bridge's private display cache.

#include <array>
#undef NDEBUG
#include <cassert>
#include <cstdio>

#include <fstream>
#include <iterator>

extern "C" int ga_core_load_checked_fd(ga_core*, int, uint64_t, ga_check_image_fn, void*);

using Image = std::vector<uint8_t>;

static int load(Session& s, const Image& image, bool file) {
    if (!file) return finish_load(&s, s.api->load_game(s.core, image.data(), image.size()));
    std::unique_ptr<FILE, int (*)(FILE*)> f(std::tmpfile(), std::fclose);
    assert(f && std::fwrite(image.data(), 1, image.size(), f.get()) == image.size());
    assert(std::fflush(f.get()) == 0);
    return Java_xyz_goosegba_arc_engine_runtime_NativeBridge_nativeLoadGameFd(
        nullptr, nullptr, reinterpret_cast<jlong>(&s), fileno(f.get()), image.size());
}

// Relocate only the two programs of our own test cart. Both fit below 32 KiB.
static Image compact(const Image& rom, uint32_t arm9) {
    Image image(0x8000);
    std::copy_n(rom.begin(), 0x200, image.begin());
    for (int field : {0x20, 0x30}) {
        uint32_t offset, size, dest = field == 0x20 ? arm9 : 0x6000;
        std::memcpy(&offset, &rom[field], 4);
        std::memcpy(&size, &rom[field + 12], 4);
        assert(offset + size <= rom.size() && dest + size <= image.size());
        std::copy_n(rom.begin() + offset, size, image.begin() + dest);
        std::memcpy(&image[field], &dest, 4);
    }
    return image;
}

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    std::ifstream file(argv[1], std::ios::binary);
    const Image rom(std::istreambuf_iterator<char>(file), {});
    assert(rom.size() == 0x40000 && std::memcmp(rom.data(), "GA NDS TEST", 11) == 0);
    Session s;
    s.v2 = ga_core_query_api(GA_CORE_ABI_V2, sizeof(ga_core_api_v2));
    assert(s.v2);
    s.api = s.v2->base;
    ga_callbacks callbacks{&s, on_video, on_audio};
    s.core = s.api->create(&callbacks);
    assert(s.core && load(s, rom, false) == GA_OK);
    auto run = [&](int n, uint32_t buttons = 0) {
        ga_input_state input{};
        input.buttons = buttons;
        while (n-- > 0) assert(s.api->run_frame(s.core, &input) == GA_OK);
    };
    auto progress = [&] {
        std::array<uint32_t, 11> words{};
        assert(s.api->memory_read(s.core, GA_MEM_WORK_RAM, 0x200100, words.data(), sizeof(words)) == GA_OK);
        assert(words[0] == 0x39544147);
        return words;
    };
    run(60);
    run(2, GA_BTN_START);
    run(3);
    const auto before = progress();
    const auto frame = s.frame_argb;
    const auto bytes = s.api->save_ram_size(s.core);
    assert(before[3] == 1 && bytes && s.api->save_ram_dirty(s.core));
    const auto data = s.api->save_ram_data(s.core);
    assert(data);
    const Image save(data, data + bytes);
    // Even a valid, same-size replacement must retain the old cart on a digest mismatch.
    {
        auto replacement = rom;
        replacement.back() ^= 1;
        std::unique_ptr<FILE, int (*)(FILE*)> f(std::tmpfile(), std::fclose);
        assert(f && std::fwrite(replacement.data(), 1, replacement.size(), f.get()) == replacement.size());
        assert(std::fflush(f.get()) == 0);
        const int fd = fileno(f.get());
        assert(lseek(fd, 19, SEEK_SET) == 19);
        struct Expected { const Image& rom; int calls; } expected{rom, 0};
        auto verify = [](void* arg, const uint8_t* image, size_t size) {
            auto* check = static_cast<Expected*>(arg);
            check->calls++;
            assert(check->rom.size() == size && check->rom.back() != image[size - 1]);
            return static_cast<int>(GA_ERR_INVALID);
        };
        assert(ga_core_load_checked_fd(s.core, fd, replacement.size(), verify, &expected) == GA_ERR_INVALID);
        assert(expected.calls == 1 && lseek(fd, 0, SEEK_CUR) == 19);
        assert(s.frame_argb == frame && progress() == before && s.api->save_ram_dirty(s.core));
        assert(s.api->save_ram_size(s.core) == bytes && !std::memcmp(save.data(), s.api->save_ram_data(s.core), bytes));
    }
    auto reject = [&](const Image& image, int error) {
        for (bool fd : {false, true}) {
            assert(load(s, image, fd) == error);
            assert(s.screens == 2 && s.frame_w == 256 && s.frame_h == 384 && s.frame_argb == frame);
            assert(progress() == before && s.api->save_ram_dirty(s.core));
            assert(s.api->save_ram_size(s.core) == bytes);
            const auto current = s.api->save_ram_data(s.core);
            assert(current && !std::memcmp(save.data(), current, bytes));
        }
    };
    reject(Image(100), GA_ERR_INVALID);
    auto dsi = rom;
    dsi[0x12] = 3;
    reject(dsi, GA_ERR_UNSUPPORTED);
    auto small = compact(rom, 0x4000);
    reject(small, GA_ERR_INVALID);
    run(2);
    assert(progress()[1] == before[1] + 2);

    // The two homebrew conventions stay usable. An ordinary cart's padded
    // length first exceeds 32 KiB when its input contains one further byte.
    assert(load(s, compact(rom, 0x1000), true) == GA_OK);
    assert(s.frame_argb.empty() && s.screens == 2);
    auto homebrew = small;
    std::memcpy(homebrew.data() + 12, "####", 4);
    assert(load(s, homebrew, false) == GA_OK);
    small.push_back(0);
    assert(load(s, small, true) == GA_OK);
    s.api->destroy(s.core);
}
