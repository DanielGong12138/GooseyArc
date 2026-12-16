/* SPDX-License-Identifier: GPL-3.0-only
 * Regression for state restores on the boundary between linear GBA windows.
 * Use the host mGBA adapter test harness with a synthetic 96 MiB cartridge. */
#include "../../main/cpp/mgba_core.c"
#include <mgba/internal/arm/isa-inlines.h>
#include <assert.h>
#include <stdio.h>

int main(void) {
    const size_t bytes = 3u * SIZE_CART0;
    uint8_t* image = calloc(bytes, 1);
    assert(image);
    image[3] = 0xea;
    image[0xb2] = 0x96;
    memcpy(image + 0xac, "TEST", 4);
    ga_core* c = create(NULL);
    assert(c && load_game(c, image, bytes) == GA_OK);
    free(image);
    struct GBA* gba = c->core->board;
    struct ARMCore* cpu = gba->cpu;
    const size_t size = state_size(c);
    void* state = malloc(size);
    assert(state);
    int failures = 0;
    for (unsigned window = 1; window <= 2; ++window) {
        const uint32_t pc = BASE_CART0 + window * SIZE_CART0;
        for (unsigned thumb = 0; thumb <= 1; ++thumb) {
            const unsigned step = thumb ? WORD_SIZE_THUMB : WORD_SIZE_ARM;
            for (unsigned zero = 0; zero <= 3; ++zero) {
                reset(c);
                const uint32_t first = zero & 1 ? 0 : (thumb ? 0x46c0 : 0xe1a00000);
                const uint32_t next = zero & 2 ? 0 : (thumb ? 0x46d2 : 0xe1a02002);
                // Distinct marker at the same offset of the *following* window.
                const uint32_t marker = 0x12345678;
                uint8_t* start = c->rom + window * SIZE_CART0;
                memcpy(start - step, &first, step);
                memcpy(start, &next, step);
                memcpy(start + SIZE_CART0 - step, &marker, step);
                cpu->cpsr.t = thumb;
                cpu->gprs[ARM_PC] = pc - step;
                if (thumb) ThumbWritePC(cpu);
                else ARMWritePC(cpu);
                assert(cpu->gprs[ARM_PC] == pc);
                assert(cpu->prefetch[0] == first && cpu->prefetch[1] == next);
                assert(state_save(c, state, size) == GA_OK);
                reset(c);
                assert(state_load(c, state, size) == GA_OK);
                const int ok = cpu->gprs[ARM_PC] == pc && cpu->cpsr.t == thumb &&
                    cpu->prefetch[0] == first && cpu->prefetch[1] == next &&
                    cpu->memory.activeRegion == (uint32_t*)start;
                printf("window=%u thumb=%u zero=%u pc=%08x expected=%08x,%08x actual=%08x,%08x %s\n",
                       window, thumb, zero, cpu->gprs[ARM_PC], first, next,
                       cpu->prefetch[0], cpu->prefetch[1], ok ? "OK" : "FAIL");
                failures += !ok;
            }
        }
    }
    free(state);
    destroy(c);
    printf("failures=%d/16\n", failures);
    return failures != 0;
}
