// SPDX-License-Identifier: GPL-3.0-only
// Independent NDK executable. No model, user data, GPU or Android application required.
#include "../../main/cpp/ga_m2m.cpp"

#if defined(GA_SME_TILES)
namespace {
constexpr int first = 9, last = 41, stride = 53, guard = 32;
uint32_t seed = 0x7a2b5d19;
int sample() {
    seed ^= seed << 13;
    seed ^= seed >> 17;
    seed ^= seed << 5;
    return int(seed % 255) - 127;
}

// Interpret the one-row SDOT representation without sharing any tile addressing.
float reference(const int8_t* w, const ProjectionInput& single, int d, float scale, float bias) {
    int32_t hi = 0, lo = 0;
    for (int i = 0; i < d; ++i) {
        int k = (i / 16) * 32 + (i % 16);
        hi += int32_t(w[i]) * single.packed[k];
        lo += int32_t(w[i]) * single.packed[k + 16];
    }
    const float raw = (float(hi) + float(lo) / 254.f) * single.step[0];
    return std::fma(scale, raw, bias);
}

bool one(Workers& pool, Workers& scalar, int n, int d, size_t& compared) {
    std::vector<int8_t> w(stride * d);
    Vec x(n * d), scales(stride), bias(stride), expected(n * stride);
    for (auto& v : w) v = int8_t(sample());
    for (auto& v : x) v = sample() * .0137f;
    for (auto& v : scales) v = sample() * .00017f;
    for (auto& v : bias) v = sample() * .00093f;
    pool.beginBatch(n);
    const ProjectionInput batch(pool, x.data(), n, d);
    const int rows = n / 8 * 8;
    if (!batch.packed || !batch.matrixTiles || bool(batch.tiled) != (rows != 0)) return false;
    for (int j = 0; j < rows; ++j) {
        const ProjectionInput single(scalar, x.data() + j * d, 1, d);
        if (!single.packed || single.matrixTiles || single.step[0] != batch.step[j]) return false;
        for (int r = first; r < last; ++r)
            expected[j * stride + r] = reference(w.data() + r * d, single, d, scales[r], bias[r]);
    }
    for (bool add : {false, true}) {
        Vec output(n * stride + 2 * guard);
        for (auto& v : output) v = sample() * .731f;
        const Vec before = output;
        int done = streamGroups(w.data(), batch.tiled, batch.step, scales.data(), bias.data(),
                                output.data() + guard, d, stride, n, first, last, add);
        if (done != rows) {
            std::fprintf(stderr, "SME processed %d, expected %d\n", done, rows);
            return false;
        }
        for (int i = 0; i < int(output.size()); ++i) {
            const int pos = i - guard;
            const bool written = pos >= 0 && pos < rows * stride &&
                                 pos % stride >= first && pos % stride < last;
            float correct = before[i];
            if (written) {
                correct = add ? correct + expected[pos] : expected[pos];
                ++compared;
            }
            if (std::memcmp(&correct, &output[i], sizeof(float)) != 0) {
                std::fprintf(stderr, "add=%d offset=%d active=%d got=%a expected=%a\n",
                             int(add), pos, int(written), output[i], correct);
                return false;
            }
        }
    }
    return true;
}
} // namespace
#endif

int main() {
#if defined(GA_SME_TILES)
    if (!(getauxval(AT_HWCAP2) & HWCAP2_SME_I8I32)) return 77;
    Workers pool(6), scalar(1);
    if (!pool.supportsWideBatch()) return 77;
    size_t compared = 0;
    for (int d : {512, 1024, 2048, 4096}) {
        for (int n : {7, 8, 9, 15, 16, 17, 23, 24, 32, 47, 72, 145, 512}) {
            if (!one(pool, scalar, n, d, compared)) {
                std::fprintf(stderr, "FAIL n=%d d=%d\n", n, d);
                return 1;
            }
        }
        std::printf("PASS d=%d all 13 lengths, add and replace, guard and tail\n", d);
    }
    std::printf("PASS SME 104 cases, %zu values bit-exact vs scalar, six workers\n", compared);
    return 0;
#else
    return 77;
#endif
}
