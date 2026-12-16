/* SPDX-License-Identifier: GPL-3.0-only
 * Standalone POSIX host test. Link as gba_cart_swap_test.c with
 * -Wl,--wrap=anonymousMemoryMap. Pass a fresh scratch-file path. */
#undef NDEBUG
#include <assert.h>
#include <stdio.h>
#include "mgba_core.c"

static int fail_map;
void* __real_anonymousMemoryMap(size_t);
void* __wrap_anonymousMemoryMap(size_t bytes) {
    if (fail_map && bytes == SIZE_CART0) return fail_map == 1 ? NULL : MAP_FAILED;
    return __real_anonymousMemoryMap(bytes);
}

typedef struct Check {
    int fd, accept, calls;
    size_t size;
} Check;

static int verify(void* user, const uint8_t* image, size_t bytes) {
    Check* v = user;
    ++v->calls;
    assert(bytes == v->size && image[bytes - 1] == 0xb4);
    if (!v->accept) return GA_ERR_INVALID;
    // The external file changes after hashing. Only the already verified
    // buffer may be handed to the running core.
    const uint8_t changed = 0xf3;
    assert(pwrite(v->fd, &changed, 1, bytes - 1) == 1);
    return GA_OK;
}

static void fixture(Check* v, size_t n, int matrix) {
    uint8_t h[0x150] = {0};
    h[3] = 0xea;
    h[0xb2] = 0x96;
    memcpy(h + 0xac, matrix ? "MXYZ" : "QAEE", 4);
    const uint8_t tail = 0xb4;
    assert(ftruncate(v->fd, n) == 0 && pwrite(v->fd, h, sizeof(h), 0) == sizeof(h));
    assert(pwrite(v->fd, &tail, 1, n - 1) == 1);
    v->size = n;
    v->calls = 0;
}

int main(int argc, char** argv) {
    assert(argc == 2);
    Check v = { .fd = open(argv[1], O_CREAT | O_EXCL | O_RDWR, 0600), .accept = 1 };
    assert(v.fd >= 0 && lseek(v.fd, 17, SEEK_SET) == 17);
    ga_core* c = create(NULL);
    assert(c && set_option(c, "gba.saveType", "sram") == GA_OK);
    fixture(&v, 3 * SIZE_CART0, 0);
    assert(ga_core_load_checked_fd(c, v.fd, v.size, verify, &v) == GA_OK && v.calls == 1);
    struct mCore* old = c->core;
    struct ARMCore* cpu = ((struct GBA*)old->board)->cpu;
    assert(GBALoad8(cpu, BASE_CART0 + v.size - 1, NULL) == 0xb4);
    GBAStore8(cpu, BASE_CART_SRAM + 0x30, 0x5a, NULL);
    assert(save_ram_dirty(c));
    const size_t sizes[] = { 1u << 20, (13u << 20) + 7, 2 * SIZE_CART0, 2 * SIZE_CART0 + 1 };
    for (unsigned i = 0; i < 4; ++i) {
        v.accept = 0;
        fixture(&v, sizes[i], i == 2);
        assert(ga_core_load_checked_fd(c, v.fd, v.size - 1, verify, &v) == GA_ERR_INVALID && !v.calls);
        assert(ga_core_load_checked_fd(c, v.fd, v.size, verify, &v) == GA_ERR_INVALID && v.calls == 1);
        assert(c->core == old && save_ram_dirty(c) && lseek(v.fd, 0, SEEK_CUR) == 17);
        v.accept = 1;
        if (i < 3) {
            for (fail_map = 1; fail_map <= 2; ++fail_map) {
                fixture(&v, sizes[i], i == 2);
                assert(ga_core_load_checked_fd(c, v.fd, v.size, verify, &v) != GA_OK && v.calls == 1);
                assert(c->core == old && save_ram_dirty(c) && lseek(v.fd, 0, SEEK_CUR) == 17);
            }
            fail_map = 0;
        }
        assert(GBALoad8(cpu, BASE_CART_SRAM + 0x30, NULL) == 0x5a);
    }
    assert(ga_core_load_checked_fd(c, v.fd, v.size, verify, &v) == GA_OK && v.calls == 2);
    assert(lseek(v.fd, 0, SEEK_CUR) == 17 && close(v.fd) == 0);
    cpu = ((struct GBA*)c->core->board)->cpu;
    assert(GBALoad8(cpu, BASE_CART0 + v.size - 1, NULL) == 0xb4);
    destroy(c);
    puts("PASS final-buffer identity 96 MiB and 64 MiB + 1, FD ownership and position, 4 size and 4 digest refusals, 6 mapping failures, dirty SRAM");
}
