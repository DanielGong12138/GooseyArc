// SPDX-License-Identifier: GPL-3.0-only
// Standalone test. Link with ga_m2m.cpp and pass the pinned weights.gam as argv[1].
#include "../../main/cpp/ga_m2m.h"

#include <algorithm>
#include <cstdio>
#include <iterator>
#include <memory>
#include <vector>

int main(int argc, char** argv) {
    if (argc != 2) return 2;
    char error[160]{};
    std::unique_ptr<ga_m2m, decltype(&ga_m2m_close)> model(
        ga_m2m_open(argv[1], 2, error, sizeof(error)), ga_m2m_close);
    if (!model) {
        std::fprintf(stderr, "%s\n", error);
        return 3;
    }
    // Same short sentence as DialogueReaderTest. Token IDs from the pinned
    // vocabulary, reference outputs from the original unbatched CPU decoder.
    const int32_t src[] = {128022, 19539, 1197, 3773, 5, 2}; // Open the door.
    const int32_t zh = 128102;
    const int32_t expected[] = {22, 108876, 12733, 37};
    int32_t out[GA_M2M_MAX_TOKENS]{};
    int budget = 3;
    const auto cancel = [](void* value) { return --*static_cast<int*>(value) == 0; };
    int n = ga_m2m_internal::generate(model.get(), src, std::size(src), zh, out, std::size(out),
                                      error, sizeof(error), {cancel, &budget});
    if (n != GA_M2M_RUNTIME || budget != 0) return 4;

    // A cancelled request must not poison later calls, even with a tight cap.
    n = ga_m2m_generate(model.get(), src, std::size(src), zh, out, 3, error, sizeof(error));
    if (n != GA_M2M_LIMIT) return 5;
    n = ga_m2m_generate(model.get(), src, std::size(src), zh, out, 4, error, sizeof(error));
    if (n != 4 || !std::equal(std::begin(expected), std::end(expected), out)) return 6;

    // Generate past the initial 16-position KV allocation.
    std::vector<int32_t> repeated{src[0]}, answer{expected[0]};
    for (int i = 0; i < 6; ++i) {
        repeated.insert(repeated.end(), std::begin(src)+1, std::end(src)-1);
        answer.insert(answer.end(), {expected[1], expected[2], i == 5 ? expected[3] : 4});
    }
    repeated.push_back(2);
    n = ga_m2m_generate(model.get(), repeated.data(), repeated.size(), zh, out, std::size(out),
                        error, sizeof(error));
    if (n != static_cast<int>(answer.size()) || !std::equal(answer.begin(), answer.end(), out)) return 7;
    // Mix languages and output lengths, with a permanently invalid lane
    // between valid ones. The long sentence outlives the initial KV cache.
    constexpr int stride = GA_M2M_MAX_TOKENS;
    const std::vector<int32_t> rows[] = {
        {std::begin(src), std::end(src)}, {}, repeated,
        {128023, 234, 841, 2}, {128046, 22, 124336, 114028, 21126, 11840, 37, 2},
        {128022, 110013, 2}, {128022, 19539, 1197, 3773, 5, 2}, {128023, 234, 841, 2}
    };
    constexpr int size = std::size(rows);
    int32_t ids[size*stride]{}, lengths[size]{}, results[size*stride]{}, counts[size]{};
    for (int i=0;i<size;++i) {
        std::copy(rows[i].begin(),rows[i].end(),ids+i*stride);
        lengths[i]=static_cast<int32_t>(rows[i].size());
    }
    auto batch = [&](ga_m2m_internal::Stop stop) {
        return ga_m2m_internal::generateBatch(model.get(),zh,ids,lengths,size,results,counts,stop);
    };
    if (batch({}) || counts[1]!=GA_M2M_INVALID) return 8;
    for (int i=0;i<size;++i) {
        if (i==1) continue;
        const int32_t* ref;
        int count;
        if (i==0 || i==6) { ref=expected; count=std::size(expected); }
        else if (i==2) { ref=answer.data(); count=static_cast<int>(answer.size()); }
        else {
            count=ga_m2m_generate(model.get(),ids+i*stride,lengths[i],zh,out,stride,error,sizeof(error));
            ref=out;
        }
        if (count<=0 || counts[i]!=count || !std::equal(ref,ref+count,results+i*stride)) return 9;
        if (!std::all_of(ref,ref+count,[](int32_t id){ return id>=4 && id<128004; })) return 10;
    }
    // An oversized batch must still run the two leading lanes together.
    // Cancel at the start of the second group. Its first row is one token
    // too long to fit beside the first two. Serial execution would finish
    // only the first lane before the cancellation.
    std::swap_ranges(ids,ids+stride,ids+2*stride);
    std::swap(lengths[0],lengths[2]);
    lengths[3]=stride+1-lengths[0]-lengths[2];
    const int eos=3*stride+lengths[3]-1;
    std::fill(ids+3*stride+1,ids+eos,22);
    ids[eos]=2;
    const auto groupDone=[](void* p) { return static_cast<int32_t*>(p)[0]>0; };
    if (batch({groupDone,counts})!=GA_M2M_RUNTIME || counts[0]!=static_cast<int>(answer.size()) ||
        counts[2]!=4 || counts[3]!=GA_M2M_INVALID) return 11;
    // French to Japanese: a short line previously filled all 256 positions
    // with "<". A literal comparison in another lane must retain its symbol.
    // The third lane permits "<" but must not get stuck repeating it.
    constexpr int ja=128046;
    const std::vector<int32_t> guards[] = {
        {128028, 4321, 55321, 568, 769, 96387, 93336, 2},
        {128028, 161, 5966, 168, 2}, // 1 < 2
        {128028, 4321, 55321, 568, 769, 96387, 93336, 12952, 2}
    };
    for (size_t i=0;i<std::size(guards);++i) {
        lengths[i]=static_cast<int>(guards[i].size());
        std::copy(guards[i].begin(),guards[i].end(),ids+i*stride);
    }
    if (ga_m2m_internal::generateBatch(model.get(),ja,ids,lengths,std::size(guards),results,counts,{})) return 12;
    for (size_t i=0;i<std::size(guards);++i) {
        n=ga_m2m_generate(model.get(),ids+i*stride,lengths[i],ja,out,stride,error,sizeof(error));
        if (n<=0 || n>32 || counts[i]!=n || !std::equal(out,out+n,results+i*stride)) return 13;
        const int marks=std::count(out,out+n,5966)+std::count(out,out+n,12952);
        if ((i==0 && marks) || (i==1 && marks!=1) || marks>3) return 14;
    }
    // Corrupted German OCR ended three distinct clauses with commas. M2M
    // emitted a leading space plus 51 identical five-piece clauses and EOS.
    // Count decoder checkpoints instead of timing the test or inspecting
    // a partial (invalid) result. Exhausting the budget is a different error.
    const int32_t loop[] = {
        128020,105,2503,98,20695,1199,633,230,477,67982,75,2477,4,7676,2503,
        9431,22,1266,1454,5154,1266,1689,5456,4,65354,4376,493,2664,4,2
    };
    budget=1024;
    n=ga_m2m_internal::generate(model.get(),loop,std::size(loop),zh,out,stride,
                                error,sizeof(error),{cancel,&budget});
    if (n!=GA_M2M_LIMIT || budget<=0) return 15;
    const int32_t list[]={128022,2540,4216,4298,6027,6883,376,2}; // 1, 2, 3, 4, 5, 6
    const int32_t numbers[]={22,14212,42,8061,42,5075,42,9404,42,10637,42,19948};
    const std::vector<int32_t> recovery[] = {
        {std::begin(src),std::end(src)}, {std::begin(loop),std::end(loop)},
        {std::begin(list),std::end(list)}, repeated
    };
    for (size_t i=0;i<std::size(recovery);++i) {
        lengths[i]=static_cast<int>(recovery[i].size());
        std::copy(recovery[i].begin(),recovery[i].end(),ids+i*stride);
    }
    budget=1024;
    if (ga_m2m_internal::generateBatch(model.get(),zh,ids,lengths,std::size(recovery),
                                       results,counts,{cancel,&budget}) || budget<=0) return 16;
    if (counts[0]!=4 || !std::equal(std::begin(expected),std::end(expected),results) ||
        counts[1]!=GA_M2M_LIMIT ||
        counts[2]!=static_cast<int>(std::size(numbers)) ||
        !std::equal(std::begin(numbers),std::end(numbers),results+2*stride) ||
        counts[3]!=static_cast<int>(answer.size()) ||
        !std::equal(answer.begin(),answer.end(),results+3*stride)) return 17;
    std::puts("M2M runaway phrase rejection, per-row isolation, numeric list and genuine repeats passed");
    std::puts("M2M repeat limit, literal comparisons and per-row markup guards passed");
    std::puts("Mixed-language batch equivalence, causal prefixes, row retirement and cancellation passed");
    std::puts("M2M cancellation, reuse, output limit, exact tokens and KV growth passed");
}
