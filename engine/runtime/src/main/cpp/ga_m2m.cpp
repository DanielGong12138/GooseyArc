// SPDX-License-Identifier: GPL-3.0-only
// GooseyArc CPU inference for M2M100-418M and optional bilingual Marian weights.
// Only the int8 matrix payloads are accessed in place. Small f32 tables
// are copied, so even an odd byte offset in an APK is a valid model base.
#ifndef _FILE_OFFSET_BITS
#define _FILE_OFFSET_BITS 64
#endif
#include "ga_m2m.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <condition_variable>
#include <cstdio>
#include <cstring>
#include <fcntl.h>
#include <limits>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <sys/mman.h>
#include <sys/stat.h>
#include <thread>
#include <unistd.h>
#include <unordered_map>
#include <utility>
#include <vector>
#if defined(__aarch64__)
#include <arm_neon.h>
#if defined(__ANDROID__)
#include <sys/auxv.h>
#include <asm/hwcap.h>
#if defined(HWCAP2_SME_I8I32) && defined(__clang__) && __clang_major__ >= 19 && __has_include(<arm_sme.h>)
#include <arm_sme.h>
#define GA_SME_TILES 1
#endif
#include <sched.h>
#endif
#elif defined(__AVX2__)
#include <immintrin.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

namespace {
// Only these profiles are supported. File headers never choose arbitrary
// dimensions or layer counts. Both use 64-channel attention heads.
struct Shape {
    int D,H,L,F,V,pad,eos;
    size_t count;
    bool english;
    size_t tableSize() const { return 64+128*count; }
};
constexpr Shape multi{1024,16,12,4096,128112,1,2,509,false};
constexpr Shape englishChinese{512,8,6,2048,65001,65000,0,255,true};
constexpr int DH = 64;
constexpr int maxTokens = GA_M2M_MAX_TOKENS;
using ga_m2m_internal::maxBatch;
constexpr int regularBatch = 8;
constexpr int retrySmaller = 1;
constexpr int langBase = 128004;
constexpr int languages = 100;
constexpr size_t maxFile = 480u << 20;
using Vec = std::vector<float>;
using Byte = unsigned char;
static_assert(sizeof(float) == 4 && std::numeric_limits<float>::is_iec559, "requires IEEE float32");

void require(bool ok, const char* why) {
    if (!ok) throw std::runtime_error(why);
}
void message(char* err, size_t n, const char* text) {
    if (err && n) std::snprintf(err, n, "%s", text);
}
template<typename T> T readLE(const Byte* p) {
    T x;
    std::memcpy(&x, p, sizeof(T));
    return x;
}
bool isLanguage(int32_t id) { return id >= langBase && id < langBase + languages; }

class Mapping {
    void* base = MAP_FAILED;
    size_t mapped = 0;
public:
    const Byte* bytes;
    const size_t length;
    Mapping(int fd, int64_t off, int64_t len) : length(static_cast<size_t>(len)) {
        const uint16_t endian = 1;
        require(*reinterpret_cast<const Byte*>(&endian) == 1, "requires little endian");
        struct stat st{};
        require(fd >= 0 && fstat(fd,&st)==0 && S_ISREG(st.st_mode), "invalid file");
        require(off >= 0 && len >= static_cast<int64_t>(englishChinese.tableSize()) &&
                len <= static_cast<int64_t>(maxFile) && off <= st.st_size &&
                len <= st.st_size - off, "model outside file bounds");
        const long page = sysconf(_SC_PAGESIZE);
        require(page > 0 && page <= (1<<20), "invalid page size");
        const size_t prefix = static_cast<size_t>(off % page);
        mapped = prefix + length;
        base = mmap(nullptr, mapped, PROT_READ, MAP_PRIVATE, fd, static_cast<off_t>(off - prefix));
        require(base != MAP_FAILED,"mmap failed");
        bytes = static_cast<const Byte*>(base) + prefix;
    }
    void prefetch() const {
        // The first decoder step touches almost every row. Resolve read faults
        // on the model-loading worker, before a new page needs the decoder.
#ifdef MADV_POPULATE_READ
        if (madvise(base,mapped,MADV_POPULATE_READ)==0) return;
#endif
        (void)madvise(base,mapped,MADV_WILLNEED);
    }
    Mapping(const Mapping&) = delete;
    Mapping& operator=(const Mapping&) = delete;
    ~Mapping() { if (base != MAP_FAILED) munmap(base,mapped); }
};

struct Matrix {
    const int8_t* values = nullptr;
    Vec scales;
    int rows = 0, cols = 0;
    const int8_t* row(int r) const { return values + static_cast<size_t>(r) * cols; }
};

// Resolve every name and shape once. The decoder never consults untrusted
// offsets, dimensions or pointers from the file after initialization.
class Index : public Shape {
    struct Entry { uint32_t type, rows, cols; uint64_t data, scales; };
    std::unordered_map<std::string,Entry> entries;
    const Mapping& file;
    std::vector<std::pair<size_t,size_t>> ranges;
    void reserve(uint64_t offset, uint64_t length) {
        require(offset >= tableSize() && offset%64==0 &&
                offset <= file.length && length <= file.length - offset, "invalid tensor extent");
        ranges.emplace_back(static_cast<size_t>(offset), static_cast<size_t>(offset + length));
    }
    Entry consume(const std::string& name, int type, int rows, int cols) {
        auto it = entries.find(name);
        if (it == entries.end()) throw std::runtime_error("missing tensor " + name);
        const auto entry = it->second;
        entries.erase(it);
        if (entry.type != static_cast<unsigned>(type) || entry.rows != static_cast<unsigned>(rows) ||
            entry.cols != static_cast<unsigned>(cols))
            throw std::runtime_error("invalid shape " + name);
        return entry;
    }
    Vec floats(uint64_t off, int n, bool positive) {
        Vec out(n);
        std::memcpy(out.data(), file.bytes + off, n*sizeof(float));
        for (float x : out)
            require(std::isfinite(x) && (!positive || x>0), "invalid float table");
        return out;
    }
public:
    Index(const Mapping& input,const Shape& shape) : Shape(shape),file(input) {
        require(input.length>=tableSize(),"truncated model");
        const Byte* p = file.bytes;
        require(std::memcmp(p,english ? "GAOPUS1\0" : "GAM2M1\0\0",8)==0,"bad magic");
        const int expected[] = {1,static_cast<int>(count),V,D,H,L,L,F,pad,0,eos};
        for (int i=0; i<11; ++i) require(readLE<uint32_t>(p+8+4*i)==static_cast<uint32_t>(expected[i]),"incompatible model");
        const auto positions = readLE<uint32_t>(p+52);
        require(positions >= maxTokens+2 && positions <= 8192 &&
                readLE<uint64_t>(p+56)==0,"invalid position limits");
        for (size_t i=0; i<count; ++i) {
            const Byte* t = p + 64 + i*128;
            size_t n=0;
            while (n<96 && t[n]) { require(t[n]>=33 && t[n]<=126,"invalid tensor name"); ++n; }
            require(n>0 && n<96 && readLE<uint32_t>(t+108)==0, "invalid tensor record");
            const Entry e{readLE<uint32_t>(t+96),readLE<uint32_t>(t+100),readLE<uint32_t>(t+104),
                          readLE<uint64_t>(t+112),readLE<uint64_t>(t+120)};
            require(e.rows && e.cols && e.rows<=unsigned(V) && (e.cols<=unsigned(F) ||
                        (english && e.type==1 && e.rows==1 && e.cols==unsigned(V))), "invalid tensor dimensions");
            const uint64_t count = static_cast<uint64_t>(e.rows)*e.cols;
            if (e.type==1) {
                require(!e.scales && (e.rows==1 || (english && e.rows==512 && e.cols==512)), "unexpected float tensor");
                reserve(e.data, count*4);
            } else {
                require(e.type==2, "unsupported tensor type");
                reserve(e.data, count);
                reserve(e.scales, e.rows*4ULL);
            }
            require(entries.emplace(std::string(reinterpret_cast<const char*>(t),n),e).second,
                    "duplicate tensor name");
        }
        std::sort(ranges.begin(), ranges.end());
        for (size_t i=1;i<ranges.size();++i)
            require(ranges[i-1].second<=ranges[i].first,"overlapping tensors");
    }
    Vec positions() {
        const auto e=consume("model.positions.weight",1,512,D);
        return floats(e.data,512*D,false);
    }
    Vec vector(const std::string& name, int n) {
        const auto e = consume(name,1,1,n);
        return floats(e.data,n,false);
    }
    Matrix matrix(const std::string& name, int rows, int cols) {
        const auto e = consume(name,2,rows,cols);
        return {reinterpret_cast<const int8_t*>(file.bytes+e.data),floats(e.scales,rows,true),rows,cols};
    }
    void finish() const { require(entries.empty(),"unexpected tensors"); }
};

// Fixed workers process disjoint output rows. No thread is created per token.
class Workers {
    using Task = void(*)(void*);
    std::mutex mutex;
    std::condition_variable ready[2], finished;
    std::vector<std::thread> threads;
    int total;
    // Only poll when all eight cores are available. A sleeping worker
    // joins a short job only if the caller is still accepting readers.
    static constexpr int pollBudget=32000;
    bool shortPoll=false;
    std::atomic<int> pending{0};
    std::atomic<unsigned> version[2]{{0},{0}};
    bool stopping=false, dense=false;
    Task task=nullptr;
    void* context=nullptr;
    // On short jobs the caller may consume every remaining chunk while a
    // worker is still asleep. The upper bits identify a job and the low
    // byte includes the accepting flag, eligibility and active reader count.
    // A reader lease keeps the caller's stack frame alive until it returns.
    static constexpr uint64_t accepting=128, extended=64, readers=63, unit=256;
    std::atomic<uint64_t> phase{0};
    uint64_t serial=0;
    void follow(int group) {
        uint64_t prior=0;
        for (;;) {
            uint64_t next=phase.load(std::memory_order_acquire);
            for (int i=0;i<pollBudget && next/unit==prior;++i)
                next=phase.load(std::memory_order_acquire);
            if (next/unit==prior || (group && !(next&extended))) {
                std::unique_lock<std::mutex> lk(mutex);
                ready[group].wait(lk,[&] {
                    next=phase.load(std::memory_order_acquire);
                    return stopping || (next/unit!=prior && (!group || (next&extended)));
                });
                if (stopping) return;
            }
            prior=next/unit;
            while (next/unit==prior && (next&accepting) && (!group || (next&extended))) {
                if (!phase.compare_exchange_weak(next,next+1,std::memory_order_acq_rel)) continue;
                task(context);
                const auto prev=phase.fetch_sub(1,std::memory_order_acq_rel);
                if (!(prev&accepting) && (prev&readers)==1) {
                    std::lock_guard<std::mutex> lk(mutex);
                    finished.notify_one();
                }
                break;
            }
        }
    }
    void loop(int group) {
        if (shortPoll) return follow(group);
        unsigned seen=0;
        std::unique_lock<std::mutex> lk(mutex);
        for (;;) {
            ready[group].wait(lk,[&] { return stopping || version[group]!=seen; });
            if (stopping) return;
            seen=version[group];
            lk.unlock();
            task(context);
            lk.lock();
            if (--pending==0) finished.notify_one();
        }
    }
    void stop() {
        { std::lock_guard<std::mutex> lock(mutex); stopping=true; }
        for (auto& group : ready) group.notify_all();
        for (auto& worker : threads) worker.join();
    }
public:
#if defined(__ANDROID__) && defined(__aarch64__)
    // Filled by the caller before parallel() and reused only after its barrier.
    std::vector<int8_t> packedRows, tiled;
#endif
    explicit Workers(unsigned requested) : total(static_cast<int>(std::min(requested ? requested : 2u,4u))) {
#if defined(__ANDROID__) && defined(__aarch64__)
        if (requested>=6 && sysconf(_SC_NPROCESSORS_ONLN)>=8 &&
            (getauxval(AT_HWCAP)&HWCAP_ASIMDDP)) total=6;
        // Online processors may include cores unavailable to this app.
        cpu_set_t allowed;
        shortPoll=total==6 && sched_getaffinity(0,sizeof allowed,&allowed)==0 && CPU_COUNT(&allowed)>=8;
#endif
        try {
            for (int i=1;i<total;++i) threads.emplace_back([this,i]{ loop(i>=4 ? 1 : 0); });
        } catch (...) { stop(); throw; }
    }
    ~Workers() { stop(); }
    bool supportsWideBatch() const { return total==6; }
    // The caller owns the model lock. The two extra workers remain asleep
    // for single-row requests and never participate in their completion barrier.
    void beginBatch(int lanes) { dense=total==6 && lanes>=2; }
    template<class Fn> void parallel(int n, Fn fn, int step=64) {
        if (total==1) { fn(0,n); return; }
        if (dense && step==64) step=32;
        // Claim disjoint contiguous chunks so the faster cores can contribute
        // more work. The completion barrier also protects the shared stack frame.
        std::atomic<int> next{0};
        auto run=[&] {
            for (;;) {
                const int start=next.fetch_add(step,std::memory_order_relaxed);
                if (start>=n) return;
                fn(start,std::min(n,start+step));
            }
        };
        std::unique_lock<std::mutex> lk(mutex);
        task=[](void* ptr) { (*static_cast<decltype(run)*>(ptr))(); };
        context=&run;
        if (shortPoll) {
            // Publish under the wait mutex. Claiming a job after close,
            // including between iterations of the same loop, fails the CAS.
            phase.store((++serial)*unit | accepting | (dense ? extended : 0),std::memory_order_release);
            lk.unlock();
            ready[0].notify_all();
            if (dense) ready[1].notify_all();
            run();
            if (!(phase.fetch_and(~accepting,std::memory_order_acq_rel)&readers)) return;
            for (int i=0;i<pollBudget;++i)
                if (!(phase.load(std::memory_order_acquire)&readers)) return;
            lk.lock();
            finished.wait(lk,[&] { return !(phase.load(std::memory_order_acquire)&readers); });
            return;
        }
        pending=(dense ? total : std::min(total,4))-1;
        ++version[0];
        if (dense) ++version[1];
        lk.unlock();
        ready[0].notify_all();
        if (dense) ready[1].notify_all();
        run();
        lk.lock();
        finished.wait(lk,[&] { return !pending; });
    }
};

// Matrices have 1024 or 4096 columns. Signed bytes are expanded into
// vector registers, never a dense dequantized weight buffer.
// Share each converted weight across adjacent source tokens without changing
// the accumulation order for any one token, including the forced decoder pair.
template<int Batch>
inline void dotBatch(const int8_t* w, const float* x, int n, float (&sums)[Batch]) {
#if defined(__aarch64__)
    float32x4_t s0[Batch]{}, s1[Batch]{}, s2[Batch]{}, s3[Batch]{};
    for (int i=0; i<n; i+=16) {
        auto bytes = vld1q_s8(w+i);
        auto a = vmovl_s8(vget_low_s8(bytes)), b = vmovl_high_s8(bytes);
        auto v0 = vcvtq_f32_s32(vmovl_s16(vget_low_s16(a)));
        auto v1 = vcvtq_f32_s32(vmovl_high_s16(a));
        auto v2 = vcvtq_f32_s32(vmovl_s16(vget_low_s16(b)));
        auto v3 = vcvtq_f32_s32(vmovl_high_s16(b));
        for (int j=0;j<Batch;++j) {
            const float* p=x+j*n+i;
            s0[j]=vfmaq_f32(s0[j],v0,vld1q_f32(p));
            s1[j]=vfmaq_f32(s1[j],v1,vld1q_f32(p+4));
            s2[j]=vfmaq_f32(s2[j],v2,vld1q_f32(p+8));
            s3[j]=vfmaq_f32(s3[j],v3,vld1q_f32(p+12));
        }
    }
    for (int j=0;j<Batch;++j)
        sums[j]=vaddvq_f32(vaddq_f32(vaddq_f32(s0[j],s1[j]),vaddq_f32(s2[j],s3[j])));
#elif defined(__AVX2__)
    __m256 a[Batch]{}, b[Batch]{};
    for (int i=0; i<n; i+=16) {
        auto bytes = _mm_loadu_si128(reinterpret_cast<const __m128i*>(w+i));
        auto lo = _mm256_cvtepi32_ps(_mm256_cvtepi8_epi32(bytes));
        auto hi = _mm256_cvtepi32_ps(_mm256_cvtepi8_epi32(_mm_srli_si128(bytes,8)));
        for (int j=0;j<Batch;++j) {
            const float* p=x+j*n+i;
            a[j]=_mm256_add_ps(a[j],_mm256_mul_ps(lo,_mm256_loadu_ps(p)));
            b[j]=_mm256_add_ps(b[j],_mm256_mul_ps(hi,_mm256_loadu_ps(p+8)));
        }
    }
    for (int j=0;j<Batch;++j) {
        auto sum = _mm256_add_ps(a[j],b[j]);
        auto four = _mm_add_ps(_mm256_extractf128_ps(sum,1), _mm256_castps256_ps128(sum));
        four = _mm_hadd_ps(four,four);
        sums[j]=_mm_cvtss_f32(_mm_hadd_ps(four,four));
    }
#elif defined(__SSE2__)
    __m128 a[Batch]{}, b[Batch]{};
    for (int i=0;i<n;i+=8) {
        auto bytes=_mm_loadl_epi64(reinterpret_cast<const __m128i*>(w+i));
        auto half=_mm_unpacklo_epi8(bytes,_mm_cmpgt_epi8(_mm_setzero_si128(),bytes));
        auto sign=_mm_srai_epi16(half,15);
        auto lo=_mm_cvtepi32_ps(_mm_unpacklo_epi16(half,sign));
        auto hi=_mm_cvtepi32_ps(_mm_unpackhi_epi16(half,sign));
        for (int j=0;j<Batch;++j) {
            const float* p=x+j*n+i;
            a[j]=_mm_add_ps(a[j],_mm_mul_ps(lo,_mm_loadu_ps(p)));
            b[j]=_mm_add_ps(b[j],_mm_mul_ps(hi,_mm_loadu_ps(p+4)));
        }
    }
    for (int j=0;j<Batch;++j) {
        alignas(16) float z[4];
        _mm_store_ps(z,_mm_add_ps(a[j],b[j]));
        sums[j]=z[0]+z[1]+z[2]+z[3];
    }
#else
    for (int j=0;j<Batch;++j) {
        float sum=0;
        for (int i=0;i<n;++i) sum+=w[i]*x[j*n+i];
        sums[j]=sum;
    }
#endif
}

inline float dot(const int8_t* w,const float* x,int n) {
    float sum[1];
    dotBatch(w,x,n,sum);
    return sum[0];
}

#if defined(__ANDROID__) && defined(__aarch64__)
// On ARMv8.2 with dot-product, use an int8 upper bound to reject only
// rows which cannot beat the current winner. All possible winners are
// evaluated by the original ordered FP32 dot product.
struct alignas(16) ScoreBound {
    int8_t v[multi.D];
    const int D;
    float step=0.f;
    float error=INFINITY;
    ScoreBound(const float* x,int width) : D(width) {
        static const bool supported=(getauxval(AT_HWCAP)&HWCAP_ASIMDDP)!=0;
        if (!supported) return;
        float peak=0.f;
        for (int i=0;i<D;++i) {
            if (!std::isfinite(x[i])) return;
            peak=std::max(peak,std::abs(x[i]));
        }
        if (peak<1e-16f || peak>1e16f) return;
        step=peak/127.f;
        float e=0.f, a=0.f;
        for(int i=0;i<D;++i){
            v[i]=static_cast<int8_t>(std::clamp(std::nearbyint(x[i]/step),-127.f,127.f));
            e+=std::abs(x[i]-step*v[i]);
            a+=std::abs(x[i]);
        }
        // |w_i| <= 128, so the score error before positive row scaling is
        // at most 128 ||x-step*v||_1 plus rounding. Each original lane
        // sums 64 products and the horizontal reduction has four additions.
        // 2e-5 covers these FP32 errors and the step multiply. 129 rounds
        // outwards even after accumulating 1024 nonnegative terms in FP32.
        error=129.f*(e+0.00002f*a);
    }
};
#endif

// A short menu label can otherwise decode to the same several tokens
// until the hard token limit. Only suppress a fourth consecutive cycle,
// leaving intentional source repetitions and the EOS token available.
static int repeatedPiece(const int32_t* out, int n, const int32_t* src, int length) {
    for (int width=1; width<=12 && 3*width<=n; ++width) {
        const int32_t* end=out+n;
        if (!std::equal(end-3*width,end-width,end-2*width)) continue;
        for (int i=0;i<length;++i)
            if (std::count(src,src+length,src[i])>=3) return -1;
        return out[n-width];
    }
    return -1;
}

// GAB1 standalone separators: comma, period, colon, question/exclamation,
// ideographic full stop/comma, semicolon. Marian uses different IDs.
static bool phraseEnd(int id) {
    switch (id) {
    case 4: case 5: case 9: case 24: case 30: case 37: case 42: case 78: return true;
    default: return false;
    }
}

// Three commas in otherwise distinct source clauses disable repeatedPiece.
// Reject an entire runaway lane, never return a truncated prefix or invent
// the next-best word. Leave short sounds, emphasis and repeated lists alone.
static bool runawayPhrase(bool english,const int32_t* src,int length,const int32_t* out,int n) {
    constexpr int copies=8;
    if (english || n<4*copies || !phraseEnd(out[n-1])) return false;
    ++src; length-=2; // M2M language and EOS
    if (length<8 || n*3<length*4) return false;
    const auto* last=src+length;
    const auto* end=out+n;
    for (int width=4;width<=12 && copies*width<=n;++width) {
        const auto* first=end-copies*width;
        if (!std::equal(first,end-width,first+width)) continue;
        // A multiple of a one- or two-piece cycle must not qualify as a
        // longer phrase. Require distinct content, with a single separator.
        const auto* phrase=end-width;
        if (std::any_of(phrase,end-1,phraseEnd)) continue;
        // Preserve copied numbers, labels and other shared pieces. ID 22 is a space.
        for (auto p=phrase;p<end-1;++p)
            if (*p==22 || std::find(p+1,end-1,*p)!=end-1 ||
                std::find(src,last,*p)!=last) return false;
        if (std::count_if(src,last,phraseEnd)>=copies/2) return false;
        for (auto p=src;p+1<last;++p) {
            if (!phraseEnd(*p) && std::count(p,last,*p)>=3) return false;
            if (std::search(p+1,last,p,p+2)!=last) return false;
        }
        return true;
    }
    return false;
}

// Pinned GAB1 vocabulary. Preserve source markup (also when fused with a
// neighbouring character), but do not let M2M invent an opening tag.
static bool hasOpeningMark(int id) {
    switch (id) {
    case 5966: case 12952: case 27631: case 32550: case 33311: case 65151: case 78362:
        return true;
    default: return false;
    }
}

struct PieceFilter {
    int repeated;
    bool noMarkup;
    bool excludes(int r) const {
        return r==repeated || (noMarkup && (r==5966 || r==12952)); // ▁< and <
    }
};

static PieceFilter filterPieces(bool english,int target,const int32_t* out,int n,const int32_t* src,int length) {
    const int prefix=english && target==0 ? 0 : 1;
    return {repeatedPiece(out,n,src+prefix,length-prefix-1),
            !english && std::none_of(src+prefix,src+length-1,hasOpeningMark)};
}

struct Choice {
    float score = -std::numeric_limits<float>::infinity();
    int id = 0;
};

// Match the two tokenizers. M2M has printable pieces [4, langBase) and
// EOS=2. BOS, PAD, UNK and language tags invalidate the whole decoded line.
// Marian has EOS=0, UNK=1 and a trailing PAD.
constexpr int outputRows(bool english) { return english ? englishChinese.pad : langBase; }
constexpr bool skipOutput(bool english,int r) { return english ? r==1 : r<4 && r!=multi.eos; }

// One pass over the full renderable vocabulary per step. Each group of lanes
// shares the weight loads, but has its own bounds, winner and EOS decision.
struct BatchProjection {
    // Both vocabularies end on a four-row boundary. A tile only changes
    // when bounds are computed, never the per-lane order of exact scores.
    static constexpr int tile=4;
    static_assert(outputRows(false)%tile==0 && outputRows(true)%tile==0);
    const int width;
    const Matrix& matrix;
    const Vec& bias;
    const float* hidden;
    const PieceFilter* blocked;
#if defined(__ANDROID__) && defined(__aarch64__)
    std::vector<ScoreBound> bounds;
    std::vector<int8_t> pairs;
    // Evaluate four rows and all requested pairs together. Each SMMLA
    // sees two rows and two lanes, giving four exact int32 bounds.
    template<int N> __attribute__((target("i8mm")))
    unsigned matrixCandidates(int r,int t,const Choice* best) const {
        const auto* row=matrix.row(r);
        const size_t d=width;
        const auto* packed=pairs.data()+d*t;
        int32x4_t sums[2][(N+1)/2]{};
        for (size_t i=0;i<d;i+=16) {
            int8x16_t a[2],b[2];
            for (int k=0;k<2;++k) {
                auto m=vreinterpretq_s64_s8(vld1q_s8(row+i+2*k*d));
                auto n=vreinterpretq_s64_s8(vld1q_s8(row+i+(2*k+1)*d));
                a[k]=vreinterpretq_s8_s64(vzip1q_s64(m,n));
                b[k]=vreinterpretq_s8_s64(vzip2q_s64(m,n));
            }
            for (int j=0;j<(N+1)/2;++j) {
                const int8_t* z=packed+2*(j*d+i);
                auto h=vld1q_s8(z),l=vld1q_s8(z+16);
                for (int k=0;k<2;++k) {
                    sums[k][j]=vmmlaq_s32(sums[k][j],a[k],h);
                    sums[k][j]=vmmlaq_s32(sums[k][j],b[k],l);
                }
            }
        }
        unsigned mask=0;
        for (int k=0;k<2;++k) for (int j=0;j<(N+1)/2;++j) {
            int32_t v[4];
            vst1q_s32(v,sums[k][j]);
            for(int u=0;u<4;++u) {
                const int lane=t+2*j+u%2, id=r+2*k+u/2;
                if (lane>=t+N) continue;
                const auto& bound=bounds[lane];
                float upper=(static_cast<float>(v[u])*bound.step+bound.error)*matrix.scales[id]+(bias.empty() ? 0.f : bias[id]);
                if (!(upper<best[lane].score)) mask|=1u<<((id-r)*N+lane-t);
            }
        }
        return mask;
    }

    template<int N> __attribute__((target("dotprod")))
    unsigned candidates(int r,int t,const Choice* best) const {
        const int8_t* row=matrix.row(r);
        int32x4_t sums[tile][N]{};
        for (int i=0;i<width;i+=16) {
            int8x16_t weights[tile];
            for (int k=0;k<tile;++k) weights[k]=vld1q_s8(row+static_cast<size_t>(k)*width+i);
            for (int j=0;j<N;++j) {
                auto v=vld1q_s8(bounds[t+j].v+i);
                for (int k=0;k<tile;++k) sums[k][j]=vdotq_s32(sums[k][j],weights[k],v);
            }
        }
        unsigned mask=0;
        for (int k=0;k<tile;++k) for (int j=0;j<N;++j) {
            const auto& bound=bounds[t+j];
            int sum=vaddvq_s32(sums[k][j]);
            float upper=(static_cast<float>(sum)*bound.step+bound.error)*matrix.scales[r+k]+(bias.empty() ? 0.f : bias[r+k]);
            if (!(upper<best[t+j].score)) mask|=1u<<(k*N+j);
        }
        return mask;
    }
#endif
    BatchProjection(const Matrix& m,const Vec& b,const float* x,int lanes,const PieceFilter* skip)
        : width(m.cols),matrix(m),bias(b),hidden(x),blocked(skip) {
#if defined(__ANDROID__) && defined(__aarch64__)
        bounds.reserve(lanes);
        for (int t=0;t<lanes;++t) {
            bounds.emplace_back(x+t*width,width);
            if (!std::isfinite(bounds.back().error)) {
                bounds.clear();
                break;
            }
        }
        static const bool i8mm=(getauxval(AT_HWCAP2)&HWCAP2_I8MM)!=0;
        if (i8mm && !bounds.empty() && lanes>=3) {
            // A final odd lane gets a zero partner. Ignore that partner
            // before any bounds lookup or shift when building the mask.
            pairs.resize(((lanes+1)/2)*2*width);
            for(int t=0;t<lanes;t+=2) for(int i=0;i<width;i+=8) {
                auto* out=pairs.data()+t*width+2*i;
                std::memcpy(out,bounds[t].v+i,8);
                if (t+1<lanes) std::memcpy(out+8,bounds[t+1].v+i,8);
            }
        }
#else
        (void)lanes;
#endif
    }
    template<int N> void consider(int r,int t,Choice* best) const {
        constexpr unsigned all=(1u<<N)-1;
        unsigned masks=~0u>>(32-N*tile);
#if defined(__ANDROID__) && defined(__aarch64__)
        if constexpr (N>=2) {
            if (!pairs.empty()) masks=matrixCandidates<N>(r,t,best);
            // SDOT uses only groups of 1, 2, or 4. Larger/odd tiles
            // are dispatched only when we already have an I8MM pair buffer.
            else if constexpr (N==2 || N==4) {
                if (!bounds.empty()) masks=candidates<N>(r,t,best);
            }
        } else if (!bounds.empty()) masks=candidates<N>(r,t,best);
#endif
        for (;masks;++r,masks>>=N) {
            const unsigned mask=masks&all;
            if (!mask || skipOutput(!bias.empty(),r)) continue;
            float sums[N];
            if (mask==all) dotBatch(matrix.row(r),hidden+t*width,width,sums);
            for (int j=0;j<N;++j) {
                if (!(mask&(1u<<j)) || blocked[t+j].excludes(r)) continue;
                float sum=mask==all ? sums[j] : dot(matrix.row(r),hidden+(t+j)*width,width);
                float score=matrix.scales[r]*sum+(bias.empty() ? 0.f : bias[r]);
                if (r==0 || score>best[t+j].score) best[t+j]={score,r};
            }
        }
    }
    template<int capacity=maxBatch>
    void select(Workers& pool,int lanes,Choice* winners) const {
        static_assert(capacity==1 || capacity==maxBatch);
        require(lanes>=1 && lanes<=capacity,"projection width");
        constexpr int block=1024;
        const bool english=!bias.empty();
        const int rows=outputRows(english);
        const int blocks=(rows+block-1)/block;
        auto maxima=std::make_unique<Choice[][capacity]>(blocks);
        auto project=[&](int first,int last,Choice* best) {
            for (int r=first;r<last;r+=tile) {
                int t=0;
#if defined(__ANDROID__) && defined(__aarch64__)
                if (!pairs.empty()) {
                    for (;t+8<=lanes;t+=8) consider<8>(r,t,best);
                    switch (lanes-t) {
                        case 7: consider<7>(r,t,best); continue;
                        case 6: consider<6>(r,t,best); continue;
                        case 5: consider<5>(r,t,best); continue;
                        case 3: consider<3>(r,t,best); continue;
                    }
                }
#endif
                for (;t+4<=lanes;t+=4) consider<4>(r,t,best);
                if (t+2<=lanes) { consider<2>(r,t,best); t+=2; }
                if (t<lanes) consider<1>(r,t,best);
            }
        };
        // A low-ID exact winner is a valid lower bound for every later block.
        // It also wins ties, as in a serial scan in ascending token order.
        constexpr int prefix=128;
        Choice initial[capacity];
        project(0,prefix,initial);
        pool.parallel(blocks,[&](int first,int last) {
            for (int b=first;b<last;++b) {
                std::copy_n(initial,lanes,maxima[b]);
                project(std::max(prefix,b*block),std::min(rows,(b+1)*block),maxima[b]);
            }
        },1);
        for (int t=0;t<lanes;++t) {
            winners[t]=maxima[0][t];
            for (int b=1;b<blocks;++b)
                if (maxima[b][t].score>winners[t].score) winners[t]=maxima[b][t];
        }
    }
};

// Pack each activation once per projection group, not once per 64 output
// rows of each Q/K/V matrix. The model lock serializes use of this workspace.
struct ProjectionInput {
    const float* x;
    const int n;
#if defined(__ANDROID__) && defined(__aarch64__)
    const int8_t* packed=nullptr;
    bool matrixTiles=false;
    int8_t* tiled=nullptr;
    float step[2*maxTokens];
#endif
    ProjectionInput(Workers& pool,const float* src,int count,int d) : x(src),n(count) {
#if defined(__ANDROID__) && defined(__aarch64__)
        static const bool available=(getauxval(AT_HWCAP)&HWCAP_ASIMDDP)!=0;
        if (!available || d>multi.F || d%16 || n>2*maxTokens) return;
        const auto bytes=static_cast<size_t>(n)*2*d;
        if (pool.packedRows.size()<bytes) pool.packedRows.resize(bytes);
        packed=pool.packedRows.data();
        static const bool i8mm=(getauxval(AT_HWCAP2)&HWCAP2_I8MM)!=0;
        matrixTiles=i8mm && n>=3;
#if defined(GA_SME_TILES)
        // Keep the original packed layout as well. Streaming vector length
        // is per thread, and every worker can fall back independently.
        static const bool useSme=(getauxval(AT_HWCAP2)&HWCAP2_SME_I8I32)!=0;
        if (matrixTiles && useSme && n>=8 && d%64==0) {
            if (pool.tiled.size()<bytes) pool.tiled.resize(bytes);
            tiled=pool.tiled.data();
        }
#endif
        auto packRow=[&](int j) {
            const float* v=x+d*j;
            // Tail tiles start on an eight-row boundary even when shorter.
            // The last one or two rows keep the original SDOT layout.
            const bool pair=matrixTiles && n-(j/8)*8>=3;
            const int index=pair ? j%8 : 0;
            const int group=pair ? std::min(8,n-j+index) : 1;
            int8_t* row=pool.packedRows.data()+2*d*(j-index)+32*index;
            float32x4_t peak{};
            for(int i=0;i<d;i+=4) peak=vmaxq_f32(peak,vabsq_f32(vld1q_f32(v+i)));
            const float scale=std::max(1.e-20f,vmaxvq_f32(peak))/127.f;
            step[j]=scale;
            const float inv=1.f/scale;
            for(int i=0;i<d;i+=8){
                auto p=vmulq_n_f32(vld1q_f32(v+i),inv),q=vmulq_n_f32(vld1q_f32(v+i+4),inv);
                auto a=vrndnq_f32(p),b=vrndnq_f32(q);
                auto c=vmulq_n_f32(vsubq_f32(p,a),254.f),e=vmulq_n_f32(vsubq_f32(q,b),254.f);
                // SDOT consumes 16 high/16 low bytes; SMMLA uses 8 of each.
                int8_t* hi=row+(i/16)*32*group+(i%16)*(pair ? 2 : 1);
                auto high=vmovn_s16(vcombine_s16(vmovn_s32(vcvtq_s32_f32(a)),vmovn_s32(vcvtq_s32_f32(b))));
                auto low=vmovn_s16(vcombine_s16(vmovn_s32(vcvtnq_s32_f32(c)),vmovn_s32(vcvtnq_s32_f32(e))));
                vst1_s8(hi,high);
                vst1_s8(hi+(pair ? 8 : 16),low);
                // Interleave 4 high and 4 low bytes per activation for SMOPA.
                // Each row owns eight disjoint bytes in each 64-byte vector.
                if (tiled && (j/8)*8+8<=n) {
                    auto* dst=tiled+2*d*(j-index)+8*index+16*i;
                    auto xh=vreinterpret_s32_s8(high),xl=vreinterpret_s32_s8(low);
                    vst1_s8(dst,vreinterpret_s8_s32(vzip1_s32(xh,xl)));
                    vst1_s8(dst+64,vreinterpret_s8_s32(vzip2_s32(xh,xl)));
                }
            }
        };
        // Disjoint tiles, one scale per row. Dispatch only when there is at
        // least one whole eight-row tile for each of the six native workers.
        auto pack=[&](int first,int last) {
            for (int j=first;j<last;++j) packRow(j);
        };
        if (pool.supportsWideBatch() && n>=48) pool.parallel(n,pack,8);
        else pack(0,n);
#else
        (void)pool;
        (void)d;
#endif
    }
};

#if defined(GA_SME_TILES)
// ZA3 transposes a 16x16 block of four-byte weights without a second
// model mapping. The other tiles accumulate independent groups of eight
// rows, with a high and residual plane per row, identical to I8MM.
__arm_new("za") __arm_locally_streaming __attribute__((target("sve,sme"),noinline))
static int streamGroups(const int8_t* weights,const int8_t* packed,const float* steps,
                        const float* scales,const float* bias,float* result,
                        int d,int stride,int n,int first,int last,bool add) {
    if (svcntb()!=64) return 0;
    const auto p=svptrue_b8();
    const auto zero=svdup_s32(0);
    int base=0;
    for(;base+8<=n;base+=24) {
        const int groups=n-base<16 ? 1 : n-base<24 ? 2 : 3;
        for (int r=first;r<last;r+=16) {
            svzero_za();
            const auto* w=weights+static_cast<size_t>(d)*r;
            for(int i=0;i<d;i+=64) {
                for(int row=0;row<16;++row)
                    svld1_hor_za32(3,row,p,w+row*d+i);
                for(int k=0;k<16;++k) {
                    const auto x=svreinterpret_s8_s32(svread_ver_za32_s32_m(zero,p,3,k));
                    const int8_t* data=packed+2*d*base+16*(i+4*k);
                    svmopa_za32_s8_m(0,p,p,x,svld1_s8(p,data));
                    if (groups>=2) svmopa_za32_s8_m(1,p,p,x,svld1_s8(p,data+16*d));
                    if (groups==3) svmopa_za32_s8_m(2,p,p,x,svld1_s8(p,data+32*d));
                }
            }
            const auto offset=svld1_f32(p,bias+r);
            const auto scale=svld1_f32(p,scales+r);
            for(int g=0;g<groups;++g) {
                for(int j=0;j<8;++j) {
                    const int lane=base+8*g+j;
                    const auto hi=g==0 ? svread_ver_za32_s32_m(zero,p,0,j*2) :
                        g==1 ? svread_ver_za32_s32_m(zero,p,1,j*2) : svread_ver_za32_s32_m(zero,p,2,j*2);
                    const auto lo=g==0 ? svread_ver_za32_s32_m(zero,p,0,j*2+1) :
                        g==1 ? svread_ver_za32_s32_m(zero,p,1,j*2+1) : svread_ver_za32_s32_m(zero,p,2,j*2+1);
                    const auto raw=svadd_f32_x(p,svcvt_f32_s32_x(p,hi),svdiv_n_f32_x(p,svcvt_f32_s32_x(p,lo),254.f));
                    auto value=svmla_f32_x(p,offset,svmul_n_f32_x(p,raw,steps[lane]),scale);
                    auto* out=result+stride*lane+r;
                    if(add)value=svadd_f32_x(p,svld1_f32(p,out),value);
                    svst1_f32(p,out,value);
                }
            }
        }
        if(groups!=3) return base+8*groups;
    }
    return base;
}
#endif
struct Linear {
    Matrix weight;
    Vec bias;
    Linear(Index& index,const std::string& name) : Linear(index,name,index.D,index.D) {}
    Linear(Index& index, const std::string& name, int rows, int cols)
        : weight(index.matrix(name+".weight",rows,cols)), bias(index.vector(name+".bias",rows)) {}
    template<int Batch>
    void accumulate(int r,const float* x,float* result,bool add) const {
        float sums[Batch];
        dotBatch(weight.row(r),x,weight.cols,sums);
        for (int j=0;j<Batch;++j) {
            const float y=weight.scales[r]*sums[j]+bias[r];
            float& out=result[j*weight.rows+r];
            out=add ? out+y : y;
        }
    }
#if defined(__ANDROID__) && defined(__aarch64__)
    // Each SMMLA forms two adjacent rows x two activation planes. Integer
    // partial sums are exact for all supported widths. Keep original FP32 order.
    template<int N> __attribute__((target("i8mm")))
    void projectMatrix(const ProjectionInput& input,int t,float* out,int first,int last,bool add) const {
        constexpr int pairs=2;
        const size_t d=weight.cols;
        const int8_t* packed=input.packed+2*d*t;
        for (int r=first;r<last;r+=2*pairs) {
            const int8_t* w=weight.row(r);
            int32x4_t sums[pairs][N]{};
            for (size_t i=0;i<d;i+=16) {
                int8x16_t a[pairs],b[pairs];
                for (int k=0;k<pairs;++k) {
                    auto m=vreinterpretq_s64_s8(vld1q_s8(w+i+2*k*d));
                    auto n=vreinterpretq_s64_s8(vld1q_s8(w+i+(2*k+1)*d));
                    a[k]=vreinterpretq_s8_s64(vzip1q_s64(m,n));
                    b[k]=vreinterpretq_s8_s64(vzip2q_s64(m,n));
                }
                for (int j=0;j<N;++j) {
                    const int8_t* z=packed+2*N*i+32*j;
                    auto h=vld1q_s8(z),l=vld1q_s8(z+16);
                    for (int k=0;k<pairs;++k) {
                        sums[k][j]=vmmlaq_s32(sums[k][j],a[k],h);
                        sums[k][j]=vmmlaq_s32(sums[k][j],b[k],l);
                    }
                }
            }
            // Unzip the two activation planes for four output rows. Match
            // scalar division, rescaling, fused bias and optional residual.
            const auto scale=vld1q_f32(weight.scales.data()+r);
            const auto offset=vld1q_f32(bias.data()+r);
            for (int j=0;j<N;++j) {
                auto high=vcvtq_f32_s32(vuzp1q_s32(sums[0][j],sums[1][j]));
                auto low=vcvtq_f32_s32(vuzp2q_s32(sums[0][j],sums[1][j]));
                auto raw=vaddq_f32(high,vdivq_f32(low,vdupq_n_f32(254.f)));
                auto value=vfmaq_f32(offset,vmulq_n_f32(raw,input.step[t+j]),scale);
                auto* dst=out+(t+j)*weight.rows+r;
                if (add) value=vaddq_f32(vld1q_f32(dst),value);
                vst1q_f32(dst,value);
            }
        }
    }

    // The 512/1024/2048/4096-wide projections use two signed-byte
    // planes for each activation. Represent x by scale*(high+low/254),
    // retaining the residual instead of rounding to a single byte. Each
    // int32 lane sums at most 4096 products before rescaling to float.
    // Final vocabulary scores retain their FP32 path for both models.
    template<int N> __attribute__((target("dotprod")))
    void projectResidual(const ProjectionInput& input,int t,float* out,int first,int last,bool add) const {
        const int d=weight.cols, stride=weight.rows;
        const int8_t* packed=input.packed+2*d*t;
        // Use each activation pair for two output rows. At N=4 the sixteen
        // independent integer accumulators fit in NEON registers.
        for(int r=first;r<last;r+=2){
            const int8_t* w=weight.row(r);
            int32x4_t a[2][N]{},b[2][N]{};
            for(int i=0;i<d;i+=16){
                auto m=vld1q_s8(w+i),w1=vld1q_s8(w+i+d);
                for(int j=0;j<N;++j){
                    const int8_t* hi=packed+2*(static_cast<size_t>(d)*j+i);
                    auto h=vld1q_s8(hi),l=vld1q_s8(hi+16);
                    a[0][j]=vdotq_s32(a[0][j],m,h);
                    b[0][j]=vdotq_s32(b[0][j],m,l);
                    a[1][j]=vdotq_s32(a[1][j],w1,h);
                    b[1][j]=vdotq_s32(b[1][j],w1,l);
                }
            }
            for(int k=0;k<2;++k) for(int j=0;j<N;++j){
                float value=(vaddvq_s32(a[k][j])+vaddvq_s32(b[k][j])/254.f)*input.step[t+j]*weight.scales[r+k]+bias[r+k];
                float& dst=out[(t+j)*stride+r+k];dst=add ? dst+value : value;
            }
        }
    }
#endif
    void rows(const ProjectionInput& input,float* result,int first,int last,bool add=false) const {
        const float* x=input.x;
        const int n=input.n;
#if defined(__ANDROID__) && defined(__aarch64__)
        if (input.packed && (last-first)%4==0) {
            int t=0;
            if (input.matrixTiles) {
#if defined(GA_SME_TILES)
                if (input.tiled && (last-first)%16==0)
                    t=streamGroups(weight.values,input.tiled,input.step,weight.scales.data(),bias.data(),
                                   result,weight.cols,weight.rows,n,first,last,add);
#endif
                for (;t+8<=n;t+=8) projectMatrix<8>(input,t,result,first,last,add);
                switch (n-t) {
                    case 7: projectMatrix<7>(input,t,result,first,last,add); return;
                    case 6: projectMatrix<6>(input,t,result,first,last,add); return;
                    case 5: projectMatrix<5>(input,t,result,first,last,add); return;
                    case 4: projectMatrix<4>(input,t,result,first,last,add); return;
                    case 3: projectMatrix<3>(input,t,result,first,last,add); return;
                }
            } else {
                for (;t+4<=n;t+=4) projectResidual<4>(input,t,result,first,last,add);
            }
            if (t+2<=n) {projectResidual<2>(input,t,result,first,last,add);t+=2;}
            if (t<n)projectResidual<1>(input,t,result,first,last,add);
            return;
        }
#endif
        for (int r=first;r<last;++r) {
            int t=0;
            for (;t+4<=n;t+=4) accumulate<4>(r,x+t*weight.cols,result+t*weight.rows,add);
            if (t+2<=n) {
                accumulate<2>(r,x+t*weight.cols,result+t*weight.rows,add);
                t+=2;
            }
            if (t<n) accumulate<1>(r,x+t*weight.cols,result+t*weight.rows,add);
        }
    }
    void apply(Workers& pool, const float* x, int n, float* result, bool add=false) const {
        const ProjectionInput input(pool,x,n,weight.cols);
        pool.parallel(weight.rows,[&](int first,int last) {
            rows(input,result,first,last,add);
        });
    }
};

struct Norm {
    const int D;
    Vec gain, shift;
    Norm(Index& index,const std::string& name)
        : D(index.D),gain(index.vector(name+".weight",D)),shift(index.vector(name+".bias",D)) {}
    void normalize(Workers& pool,const float* src,int n,float* dst) const {
        // Align each task with the four-row kernel to keep its arithmetic order.
        if (pool.supportsWideBatch() && n>=24) {
            pool.parallel(n,[&](int first,int last) {
                apply(src+first*D,last-first,dst+first*D);
            },4);
        } else apply(src,n,dst);
    }
    void apply(const float* src,int n,float* dst) const {
#if defined(__ANDROID__) && defined(__aarch64__)
        // Interleave separate rows so each accumulator keeps its scalar operation order.
        while (n>=4) {
            double sums[4]{},vars[4]{};
            float means[4];
            for (int i=0;i<D;++i) for (int j=0;j<4;++j) sums[j]+=src[j*D+i];
            for (int j=0;j<4;++j) means[j]=static_cast<float>(sums[j]/D);
            for (int i=0;i<D;++i) for (int j=0;j<4;++j) {
                double z=src[j*D+i]-means[j];
                vars[j]+=z*z;
            }
            for (int j=0;j<4;++j) {
                float inv=static_cast<float>(1/std::sqrt(vars[j]/D+1e-5));
                for (int i=0;i<D;++i) dst[j*D+i]=(src[j*D+i]-means[j])*inv*gain[i]+shift[i];
            }
            n-=4;
            src+=4*D;
            dst+=4*D;
        }
#endif
        for (int t=0;t<n;++t) {
            const float* x=src+t*D;
            double sum=0, variance=0;
            for (int i=0;i<D;++i) sum+=x[i];
            float mean=static_cast<float>(sum/D);
            for (int i=0;i<D;++i) {
                double z=x[i]-mean;
                variance+=z*z;
            }
            float inv=static_cast<float>(1/std::sqrt(variance/D+1e-5));
            for (int i=0;i<D;++i) dst[t*D+i]=(x[i]-mean)*inv*gain[i]+shift[i];
        }
    }
};

struct Attention {
    Linear q,k,v,o;
    Norm norm;
    Attention(Index& index,const std::string& name)
        : q(index,name+".q_proj"), k(index,name+".k_proj"), v(index,name+".v_proj"),
          o(index,name+".out_proj"),norm(index,name+"_layer_norm") {}
};

struct Layer {
    Attention self;
    std::unique_ptr<Attention> cross;
    Linear expand, reduce;
    Norm norm;
    Layer(Index& index,const std::string& prefix,bool decoder)
        : self(index,prefix+".self_attn"),
          cross(decoder ? new Attention(index,prefix+".encoder_attn") : nullptr),
          expand(index,prefix+".fc1",index.F,index.D),reduce(index,prefix+".fc2",index.D,index.F),
          norm(index,prefix+".final_layer_norm") {}
};

struct KV {
    const int D;
    Vec key,value;
    KV(int slots,int width) : D(width) {
        // Give short rows room to grow but touch only the positions in use.
        key.reserve(slots*D);
        value.reserve(slots*D);
    }
    void project(Workers& pool,const Attention& att,const ProjectionInput& input,int start=0,float* q=nullptr) {
        // Most dialogues need only a few slots, not 258 positions per decoder layer.
        const size_t end = (start+input.n)*D;
        if (key.size() < end) {
            key.resize(end);
            value.resize(end);
        }
        // Q, K and V consume the same immutable rows. Synchronize once per group.
        pool.parallel(D,[&](int first,int last) {
            if (q) att.q.rows(input,q,first,last);
            att.k.rows(input,key.data()+start*D,first,last);
            att.v.rows(input,value.data()+start*D,first,last);
        });
    }
};

// A packed encoder/cross-attention sentence is contiguous. Decoder history
// stores just the row offsets for each sentence as completed lanes retire.
struct Span {
    int first, count;
    const int* history = nullptr;
    int row(int u) const { return history ? history[u] : first+u; }
};

struct Scratch : Shape {
    Vec norm,q,att,wide;
    Scratch(int n,const Shape& shape) : Shape(shape),norm(english ? 0 : n*D),q(n*D),att(n*D),wide(n*F) {}
    void attention(Workers& pool, const Attention& layer, Vec& x, int queries,
                   KV& kv, int keys, bool append, bool causal=false, const Span* spans=nullptr) {
        // The small bilingual model normalizes after each residual addition.
        if (!english) layer.norm.normalize(pool,x.data(),queries,norm.data());
        const float* input=english ? x.data() : norm.data();
        if (append) kv.project(pool,layer,ProjectionInput(pool,input,queries,D),keys-queries,q.data());
        else layer.q.apply(pool,input,queries,q.data());
        // Independent queries read the projected keys/values and write disjoint
        // att rows. Keep each dot product and softmax in its original order.
        auto attend=[&](int first,int last) {
            // The forced decoder prefix can be evaluated together. Its first position
            // must only see itself; full source and cross attention remain unrestricted.
            for (int t=first;t<last;++t) {
                const Span span = spans ? spans[t] : Span{0,causal ? keys-queries+t+1 : keys};
                const int visible=span.count;
                for (int h=0;h<H;++h) {
                    const float* query=q.data()+t*D+h*DH;
                    float scores[maxTokens+2];
                    float best=-std::numeric_limits<float>::infinity();
                    int key=0;
    #if defined(__ANDROID__) && defined(__aarch64__)
                    for (;key+4<=visible;key+=4) {
                        const float* k[4];
                        float sums[4]{};
                        for (int j=0;j<4;++j) k[j]=kv.key.data()+span.row(key+j)*D+h*DH;
                        for (int i=0;i<DH;++i) for (int j=0;j<4;++j) sums[j]+=query[i]*k[j][i];
                        for (int j=0;j<4;++j) {
                            scores[key+j]=sums[j]*(1.f/8.f);
                            best=std::max(best,scores[key+j]);
                        }
                    }
    #endif
                    for (int u=key;u<visible;++u) {
                        const float* k=kv.key.data()+span.row(u)*D+h*DH;
                        float sum=0;
                        for (int i=0;i<DH;++i) sum+=query[i]*k[i];
                        scores[u]=sum*(1.f/8.f);
                        best=std::max(best,scores[u]);
                    }
                    float denominator=0;
                    for (int u=0;u<visible;++u) {
                        scores[u]=std::exp(scores[u]-best);
                        denominator+=scores[u];
                    }
                    float* out=att.data()+t*D+h*DH;
                    std::fill_n(out,DH,0.f);
                    for (int u=0;u<visible;++u) {
                        const float s=scores[u]/denominator;
                        const float* val=kv.value.data()+span.row(u)*D+h*DH;
                        for (int i=0;i<DH;++i) out[i]+=s*val[i];
                    }
                }
            }
        };
        if (queries>=8 && pool.supportsWideBatch()) pool.parallel(queries,attend,1);
        else attend(0,queries);
        layer.o.apply(pool,att.data(),queries,x.data(),true);
        if (english) layer.norm.normalize(pool,x.data(),queries,x.data());
    }
    void feed(Workers& pool,const Layer& layer,Vec& x,int n) {
        if (!english) layer.norm.normalize(pool,x.data(),n,norm.data());
        layer.expand.apply(pool,english ? x.data() : norm.data(),n,wide.data());
        auto activate=[&](int first,int last) {
            if (english) {
                for (int i=first;i<last;++i) wide[i]/=1.f+std::exp(-wide[i]);
            } else {
                for (int i=first;i<last;++i) wide[i]=std::max(0.f,wide[i]);
            }
        };
        if (pool.supportsWideBatch() && n>=24) pool.parallel(n*F,activate,F*4);
        else activate(0,n*F);
        layer.reduce.apply(pool,wide.data(),n,x.data(),true);
        if (english) layer.norm.normalize(pool,x.data(),n,x.data());
    }
};
} // namespace

struct ga_m2m : Shape {
    std::mutex busy;
    Mapping file;
    Matrix shared;
    Vec positions,logitsBias;
    std::vector<Layer> encoder,decoder;
    std::unique_ptr<Norm> encFinal,decFinal;
    Workers workers;

    ga_m2m(int fd,int64_t offset,int64_t len,unsigned threads,const Shape& shape=multi)
        : Shape(shape),file(fd,offset,len),workers(threads) {
        Index idx(file,*this);
        shared=idx.matrix("model.shared.weight",V,D);
        for (int i=0;i<L;++i) {
            encoder.emplace_back(idx,"model.encoder.layers."+std::to_string(i),false);
            decoder.emplace_back(idx,"model.decoder.layers."+std::to_string(i),true);
        }
        if (english) {
            positions=idx.positions();
            logitsBias=idx.vector("final_logits_bias",V);
        } else {
            encFinal.reset(new Norm(idx,"model.encoder.layer_norm"));
            decFinal.reset(new Norm(idx,"model.decoder.layer_norm"));
        }
        idx.finish();
        file.prefetch();
        // Initialize the architecture's position table during model setup
        // instead of on the first newly recognized dialogue.
        if (!english) (void)sinusoidal();
    }
    static Vec buildPositions() {
        constexpr int D=multi.D, pad=multi.pad;
        Vec positions((maxTokens+2)*D);
        for (int i=0;i<D/2;++i) {
            const double frequency=std::exp(-std::log(10000.)*i/(D/2-1));
            for (int t=0;t<maxTokens+2;++t) {
                const double phase=(pad+1+t)*frequency;
                positions[t*D+i]=static_cast<float>(std::sin(phase));
                positions[t*D+D/2+i]=static_cast<float>(std::cos(phase));
            }
        }
        return positions;
    }
    static const Vec& sinusoidal() {
        static const Vec table=buildPositions();
        return table;
    }
    void embed(int token,int pos,float* x) const {
        const float* posRow=(english ? positions : sinusoidal()).data()+pos*D;
        const auto* row=shared.row(token);
        const auto scale=shared.scales[token]*(english ? std::sqrt(512.f) : 32.f);
        for (int i=0;i<D;++i) x[i]=row[i]*scale+posRow[i];
    }
    int generateBatch(const int32_t* inputs,const int32_t* lengths,int* active,int lanes,int target,
                     int32_t* outputs,int32_t* counts,ga_m2m_internal::Stop stop) {
        std::lock_guard<std::mutex> lock(busy);
        workers.beginBatch(lanes);
        std::vector<KV> self,cross;
        self.reserve(L);
        cross.reserve(L);
        Span sentence[maxBatch];
        int total=0;
        for (int t=0;t<lanes;++t) {
            const int id=active[t];
            sentence[id]={total,lengths[id]};
            total+=lengths[id];
        }
        {
            Vec hidden(total*D);
            std::vector<Span> spans(total);
            for (int t=0;t<lanes;++t) {
                const int id=active[t];
                for (int i=0;i<lengths[id];++i) {
                    const int row=sentence[id].first+i;
                    spans[row]=sentence[id];
                    embed(inputs[id*maxTokens+i],i,hidden.data()+row*D);
                }
            }
            KV kv(total,D);
            Scratch tmp(total,*this);
            for (const auto& layer : encoder) {
                if (stop()) return GA_M2M_RUNTIME;
                tmp.attention(workers,layer.self,hidden,total,kv,total,true,false,spans.data());
                if (stop()) return GA_M2M_RUNTIME;
                tmp.feed(workers,layer,hidden,total);
            }
            if (encFinal) encFinal->normalize(workers,hidden.data(),total,hidden.data());
            // The encoder result stays unchanged across all decoder layers.
            // No other projection writes packedRows during this loop.
            const ProjectionInput encoded(workers,hidden.data(),total,D);
            for (const auto& layer : decoder) {
                if (stop()) return GA_M2M_RUNTIME;
                cross.emplace_back(total,D);
                cross.back().project(workers,*layer.cross,encoded);
            }
        }
        for (int i=0;i<L;++i) self.emplace_back(16*lanes,D);
        const int prefix=english ? 0 : 1;
        Vec hidden((1+prefix)*lanes*D);
        Scratch tmp((1+prefix)*lanes,*this);
        auto history=std::make_unique<int[][maxTokens+2]>(maxBatch);
        const bool wide=lanes>regularBatch;
        int packed=0;
        // In the first M2M step, pack EOS rows first and target rows second.
        // A lane's EOS sees only itself. Its target sees those same two rows
        // throughout all decoder layers. Only targets produce logits.
        for (int pos=prefix;lanes && pos<=maxTokens+prefix;++pos) {
            const int emitted=pos-prefix;
            const int offset=!english && !emitted ? lanes : 0;
            const int queries=offset+lanes;
            Span past[2*maxBatch],source[2*maxBatch];
            float* last=hidden.data()+offset*D;
            for (int t=0;t<lanes;++t) {
                const int id=active[t];
                if (offset) {
                    history[id][0]=packed+t;
                    past[t]={0,1,history[id]};
                    source[t]=sentence[id];
                    embed(eos,0,hidden.data()+t*D);
                }
                history[id][pos]=packed+offset+t;
                past[offset+t]={0,pos+1,history[id]};
                source[offset+t]=sentence[id];
                const int token=emitted==0 ? (english ? pad : target)
                    : outputs[id*maxTokens+emitted-1];
                embed(token,pos,last+t*D);
            }
            // A short source can still produce a long translation. Leave room
            // for a doubling allocation within the old eight-lane KV budget.
            if (wide && packed+queries>regularBatch*maxTokens/2) return retrySmaller;
            packed+=queries;
            for (int i=0;i<L;++i) {
                if (stop()) return GA_M2M_RUNTIME;
                const auto& layer=decoder[i];
                tmp.attention(workers,layer.self,hidden,queries,self[i],packed,true,false,past);
                tmp.attention(workers,*layer.cross,hidden,queries,cross[i],total,false,false,source);
                tmp.feed(workers,layer,hidden,queries);
            }
            if (stop()) return GA_M2M_RUNTIME;
            if (decFinal) decFinal->apply(last,lanes,last);
            Choice winners[maxBatch];
            PieceFilter blocked[maxBatch];
            for (int t=0;t<lanes;++t) {
                const int id=active[t];
                blocked[t]=filterPieces(english,target,outputs+id*maxTokens,emitted,inputs+id*maxTokens,lengths[id]);
            }
            BatchProjection(shared,logitsBias,last,lanes,blocked).select(workers,lanes,winners);
            int next=0;
            for (int t=0;t<lanes;++t) {
                const int id=active[t];
                const auto best=winners[t];
                if (!std::isfinite(best.score)) counts[id]=GA_M2M_RUNTIME;
                else if (best.id==eos) counts[id]=emitted;
                else if (emitted==maxTokens) counts[id]=GA_M2M_LIMIT;
                else {
                    auto* row=outputs+id*maxTokens;
                    row[emitted]=best.id;
                    if (runawayPhrase(english,inputs+id*maxTokens,lengths[id],row,emitted+1))
                        counts[id]=GA_M2M_LIMIT;
                    else active[next++]=id;
                }
            }
            lanes=next;
        }
        return 0;
    }
    int generate(const int32_t* src,int n,int target,int32_t* out,int cap, ga_m2m_internal::Stop stop) {
        std::lock_guard<std::mutex> lock(busy);
        workers.beginBatch(1);
        std::vector<KV> self,cross;
        self.reserve(L);
        cross.reserve(L);
        {
            Vec hidden(n*D);
            for (int i=0;i<n;++i) embed(src[i],i,hidden.data()+i*D);
            KV kv(n,D);
            Scratch tmp(n,*this);
            for (const auto& layer : encoder) {
                if (stop()) return GA_M2M_RUNTIME;
                tmp.attention(workers,layer.self,hidden,n,kv,n,true);
                if (stop()) return GA_M2M_RUNTIME;
                tmp.feed(workers,layer,hidden,n);
            }
            if (encFinal) encFinal->normalize(workers,hidden.data(),n,hidden.data());
            const ProjectionInput encoded(workers,hidden.data(),n,D);
            for (const auto& layer : decoder) {
                if (stop()) return GA_M2M_RUNTIME;
                cross.emplace_back(n,D);
                cross.back().project(workers,*layer.cross,encoded);
            }
        }
        for (int i=0;i<L;++i) self.emplace_back(std::min(16,cap+2),D);
        Vec hidden(2*D);
        Scratch tmp(2,*this);
        const int prefix=english ? 0 : 1;
        int token=english ? pad : target, emitted=0;
        if (!english) embed(eos,0,hidden.data());
        for (int pos=prefix;pos<=cap+prefix;++pos) {
            const int batch=(!english && pos==1) ? 2 : 1;
            float* last=hidden.data()+(batch-1)*D;
            embed(token,pos,last);
            for (int i=0;i<L;++i) {
                if (stop()) return GA_M2M_RUNTIME;
                const auto& layer=decoder[i];
                tmp.attention(workers,layer.self,hidden,batch,self[i],pos+1,true,true);
                tmp.attention(workers,*layer.cross,hidden,batch,cross[i],n,false);
                tmp.feed(workers,layer,hidden,batch);
            }
            if (stop()) return GA_M2M_RUNTIME;
            if (decFinal) decFinal->apply(last,1,last);
            const auto blocked=filterPieces(english,target,out,emitted,src,n);
            // Use the same complete vocabulary, first-block bound and lowest-ID
            // tie breaking as the batch path. Reserve only one column per block.
            Choice best;
            BatchProjection(shared,logitsBias,last,1,&blocked).select<1>(workers,1,&best);
            require(std::isfinite(best.score),"non-finite decoder result");
            token=best.id;
            if (token==eos) return emitted;
            if (emitted==cap) break;
            out[emitted++]=token;
            if (runawayPhrase(english,src,n,out,emitted)) return GA_M2M_LIMIT;
        }
        return GA_M2M_LIMIT;
    }
};

ga_m2m* ga_m2m_internal::openEnglish(int fd,int64_t off,int64_t len) {
    const unsigned threads=sysconf(_SC_NPROCESSORS_ONLN)>=8 ? 4u : 2u;
    try { return new ga_m2m(fd,off,len,threads,englishChinese); }
    catch (...) { return nullptr; }
}

// English -> Chinese uses target prefix 5. The single-target Chinese -> English
// model has the same Marian shape but no tag at all (id 5 is punctuation).
// Zero selects this direction internally. Never add it to the source tokens.
static bool validInput(const ga_m2m& m,int lang,const int32_t* src,size_t n) {
    const bool untagged=m.english && lang==0;
    if (n<(untagged ? 2u : 3u) || n>maxTokens || src[n-1]!=m.eos) return false;
    if (!untagged && (m.english ? (lang!=5 || src[0]!=5) :
                                  (!isLanguage(lang) || !isLanguage(src[0])))) return false;
    return std::all_of(src+(untagged ? 0 : 1),src+n-1,[&](int token) {
        return m.english ? token>=1 && token<m.pad : token>=3 && token<langBase;
    });
}

int ga_m2m_internal::generateBatch(ga_m2m* model,int target,const int32_t* inputs,const int32_t* lengths,
                                         int batch,int32_t* outputs,int32_t* counts,Stop stop) {
    if (!model || (model->english ? (target!=5 && target!=0) : !isLanguage(target)) || !inputs || !lengths || !outputs || !counts ||
        batch<1 || batch>maxBatch) return GA_M2M_INVALID;
    int active[maxBatch],lanes=0,totalTokens=0,longest=0;
    for (int i=0;i<batch;++i) {
        counts[i]=GA_M2M_INVALID;
        const auto* src=inputs+i*maxTokens;
        const int n=lengths[i];
        if (n<=0 || !validInput(*model,target,src,static_cast<size_t>(n))) continue;
        active[lanes++]=i;
        totalTokens+=n;
        longest=std::max(longest,n);
    }
    try {
        if (lanes>regularBatch && model->workers.supportsWideBatch() &&
            longest<=16 && totalTokens<=160) {
            // Only the trial's copy is compacted as rows reach EOS. On a
            // retry all valid rows are recomputed in their original order.
            int trial[maxBatch];
            std::copy_n(active,lanes,trial);
            const int result=model->generateBatch(inputs,lengths,trial,lanes,target,outputs,counts,stop);
            if (result!=retrySmaller) return result;
            if (stop()) return GA_M2M_RUNTIME;
            std::fill_n(counts,batch,GA_M2M_INVALID);
        }
        // Keep consecutive rows batched within the encoder budget. Decoding
        // compacts only the current group's active indices, never later rows.
        const int budget=(model->english ? 2 : 1)*maxTokens;
        for (int first=0;first<lanes;) {
            const int id=active[first];
            int end=first+1,total=lengths[id];
            while (end<lanes && end-first<regularBatch && total+lengths[active[end]]<=budget)
                total+=lengths[active[end++]];
            if (end-first>1) {
                int result=model->generateBatch(inputs,lengths,active+first,end-first,target,outputs,counts,stop);
                if (result) return result;
            } else {
                counts[id]=model->generate(inputs+id*maxTokens,lengths[id],target,outputs+id*maxTokens,maxTokens,stop);
                if (counts[id]==GA_M2M_RUNTIME) return GA_M2M_RUNTIME;
            }
            first=end;
        }
        return 0;
    } catch (...) { return GA_M2M_RUNTIME; }
}

extern "C" ga_m2m* ga_m2m_open_fd(int fd,int64_t off,int64_t len,unsigned threads,char* err,size_t err_cap) {
    message(err,err_cap,"");
    try { return new ga_m2m(fd,off,len,threads); }
    catch (const std::exception& ex) { message(err,err_cap,ex.what()); }
    catch (...) { message(err,err_cap,"initialization failed"); }
    return nullptr;
}
extern "C" ga_m2m* ga_m2m_open(const char* path,unsigned threads,char* err,size_t err_cap) {
    int fd=path ? open(path,O_RDONLY|O_CLOEXEC) : -1;
    struct stat st{};
    if (fd<0 || fstat(fd,&st)!=0) {
        if (fd>=0) close(fd);
        message(err,err_cap,"model not readable");
        return nullptr;
    }
    auto* model=ga_m2m_open_fd(fd,0,st.st_size,threads,err,err_cap);
    close(fd);
    return model;
}
extern "C" int ga_m2m_generate(ga_m2m* model,const int32_t* src,size_t length,int32_t lang,
                                int32_t* out,size_t cap,char* err,size_t err_cap) {
    return ga_m2m_internal::generate(model,src,length,lang,out,cap,err,err_cap,{});
}

int ga_m2m_internal::generate(ga_m2m* model,const int32_t* src,size_t length,int32_t lang,
                              int32_t* out,size_t cap,char* err,size_t err_cap,Stop stop) {
    message(err,err_cap,"");
    if (!model || !src || !out || !cap || cap>maxTokens || !validInput(*model,lang,src,length)) {
        message(err,err_cap,"invalid length, language, source token or EOS");
        return GA_M2M_INVALID;
    }
    try {
        int result=model->generate(src,static_cast<int>(length),lang,out,static_cast<int>(cap),stop);
        if (result==GA_M2M_LIMIT) message(err,err_cap,"generation limit reached");
        return result;
    } catch (const std::exception& ex) { message(err,err_cap,ex.what()); }
    catch (...) { message(err,err_cap,"inference failed"); }
    return GA_M2M_RUNTIME;
}
extern "C" void ga_m2m_close(ga_m2m* model) { delete model; }
