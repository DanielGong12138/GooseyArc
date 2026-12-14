// SPDX-License-Identifier: GPL-3.0-only
// GooseyArc CPU inference for the GAM2M1 export of M2M100-418M.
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
#elif defined(__AVX2__)
#include <immintrin.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

namespace {
constexpr int D = 1024;
constexpr int F = 4096;
constexpr int H = 16;
constexpr int DH = D / H;
constexpr int L = 12;
constexpr int V = 128112;
constexpr int maxTokens = GA_M2M_MAX_TOKENS;
constexpr int eos = 2;
constexpr int pad = 1;
constexpr int langBase = 128004;
constexpr int languages = 100;
constexpr size_t maxFile = 480u << 20;
constexpr size_t tocEntries = 509;
constexpr size_t tocSize = 64 + 128 * tocEntries;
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
        require(off >= 0 && len >= static_cast<int64_t>(tocSize) &&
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
class Index {
    struct Entry { uint32_t type, rows, cols; uint64_t data, scales; };
    std::unordered_map<std::string,Entry> entries;
    const Mapping& file;
    std::vector<std::pair<size_t,size_t>> ranges;
    void reserve(uint64_t offset, uint64_t length) {
        require(offset >= tocSize && offset%64==0 &&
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
    explicit Index(const Mapping& input) : file(input) {
        const Byte* p = file.bytes;
        require(std::memcmp(p,"GAM2M1\0\0",8)==0,"bad magic");
        const uint32_t expected[] = {1,tocEntries,V,D,H,L,L,F,pad,0,eos};
        for (int i=0; i<11; ++i) require(readLE<uint32_t>(p+8+4*i)==expected[i],"incompatible model");
        const auto positions = readLE<uint32_t>(p+52);
        require(positions >= maxTokens+2 && positions <= 8192 &&
                readLE<uint64_t>(p+56)==0,"invalid position limits");
        for (size_t i=0; i<tocEntries; ++i) {
            const Byte* t = p + 64 + i*128;
            size_t n=0;
            while (n<96 && t[n]) { require(t[n]>=33 && t[n]<=126,"invalid tensor name"); ++n; }
            require(n>0 && n<96 && readLE<uint32_t>(t+108)==0, "invalid tensor record");
            const Entry e{readLE<uint32_t>(t+96),readLE<uint32_t>(t+100),readLE<uint32_t>(t+104),
                          readLE<uint64_t>(t+112),readLE<uint64_t>(t+120)};
            require(e.rows && e.cols && e.rows<=V && e.cols<=F, "invalid tensor dimensions");
            const uint64_t count = static_cast<uint64_t>(e.rows)*e.cols;
            if (e.type==1) {
                require(!e.scales && e.rows==1, "unexpected float tensor");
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
    using Task = void(*)(void*,int,int);
    std::mutex mutex;
    std::condition_variable ready, finished;
    std::vector<std::thread> threads;
    int total, pending=0, rows=0;
    unsigned version=0;
    bool stopping=false;
    Task task=nullptr;
    void* context=nullptr;
    void loop(int id) {
        unsigned seen=0;
        std::unique_lock<std::mutex> lk(mutex);
        for (;;) {
            ready.wait(lk,[&] { return stopping || version!=seen; });
            if (stopping) return;
            seen=version;
            lk.unlock();
            task(context, rows*id/total, rows*(id+1)/total);
            lk.lock();
            if (--pending==0) finished.notify_one();
        }
    }
    void stop() {
        { std::lock_guard<std::mutex> lock(mutex); stopping=true; }
        ready.notify_all();
        for (auto& worker : threads) worker.join();
    }
public:
    explicit Workers(unsigned requested) : total(static_cast<int>(std::min(requested ? requested : 2u,4u))) {
        try {
            for (int i=1;i<total;++i) threads.emplace_back([this,i]{ loop(i); });
        } catch (...) { stop(); throw; }
    }
    ~Workers() { stop(); }
    template<class Fn> void parallel(int n, Fn fn) {
        if (total==1) { fn(0,n); return; }
        std::unique_lock<std::mutex> lk(mutex);
        task=[](void* ptr,int first,int last) { (*static_cast<Fn*>(ptr))(first,last); };
        context=&fn;
        rows=n;
        pending=total-1;
        ++version;
        lk.unlock();
        ready.notify_all();
        fn(0,n/total);
        lk.lock();
        finished.wait(lk,[&] { return !pending; });
    }
};

// Matrices have 1024 or 4096 columns. Signed bytes are expanded into
// vector registers, never a dense dequantized weight buffer.
inline float dot(const int8_t* w, const float* x, int n) {
#if defined(__aarch64__)
    auto s0 = vdupq_n_f32(0), s1 = s0, s2 = s0, s3 = s0;
    for (int i=0; i<n; i+=16) {
        auto bytes = vld1q_s8(w+i);
        auto a = vmovl_s8(vget_low_s8(bytes)), b = vmovl_high_s8(bytes);
        s0 = vfmaq_f32(s0, vcvtq_f32_s32(vmovl_s16(vget_low_s16(a))), vld1q_f32(x+i));
        s1 = vfmaq_f32(s1, vcvtq_f32_s32(vmovl_high_s16(a)), vld1q_f32(x+i+4));
        s2 = vfmaq_f32(s2, vcvtq_f32_s32(vmovl_s16(vget_low_s16(b))), vld1q_f32(x+i+8));
        s3 = vfmaq_f32(s3, vcvtq_f32_s32(vmovl_high_s16(b)), vld1q_f32(x+i+12));
    }
    return vaddvq_f32(vaddq_f32(vaddq_f32(s0,s1),vaddq_f32(s2,s3)));
#elif defined(__AVX2__)
    auto a = _mm256_setzero_ps(), b = a;
    for (int i=0; i<n; i+=16) {
        auto bytes = _mm_loadu_si128(reinterpret_cast<const __m128i*>(w+i));
        auto lo = _mm256_cvtepi32_ps(_mm256_cvtepi8_epi32(bytes));
        auto hi = _mm256_cvtepi32_ps(_mm256_cvtepi8_epi32(_mm_srli_si128(bytes,8)));
        a = _mm256_add_ps(a,_mm256_mul_ps(lo,_mm256_loadu_ps(x+i)));
        b = _mm256_add_ps(b,_mm256_mul_ps(hi,_mm256_loadu_ps(x+i+8)));
    }
    auto sum = _mm256_add_ps(a,b);
    auto four = _mm_add_ps(_mm256_extractf128_ps(sum,1), _mm256_castps256_ps128(sum));
    four = _mm_hadd_ps(four,four);
    return _mm_cvtss_f32(_mm_hadd_ps(four,four));
#elif defined(__SSE2__)
    __m128 a=_mm_setzero_ps(), b=a;
    for (int i=0;i<n;i+=8) {
        auto bytes=_mm_loadl_epi64(reinterpret_cast<const __m128i*>(w+i));
        auto half=_mm_unpacklo_epi8(bytes,_mm_cmpgt_epi8(_mm_setzero_si128(),bytes));
        auto sign=_mm_srai_epi16(half,15);
        auto lo=_mm_cvtepi32_ps(_mm_unpacklo_epi16(half,sign));
        auto hi=_mm_cvtepi32_ps(_mm_unpackhi_epi16(half,sign));
        a=_mm_add_ps(a,_mm_mul_ps(lo,_mm_loadu_ps(x+i)));
        b=_mm_add_ps(b,_mm_mul_ps(hi,_mm_loadu_ps(x+i+4)));
    }
    alignas(16) float z[4];
    _mm_store_ps(z,_mm_add_ps(a,b));
    return z[0]+z[1]+z[2]+z[3];
#else
    float sum=0;
    for (int i=0;i<n;++i) sum+=w[i]*x[i];
    return sum;
#endif
}

struct Linear {
    Matrix weight;
    Vec bias;
    Linear(Index& index, const std::string& name, int rows=D, int cols=D)
        : weight(index.matrix(name+".weight",rows,cols)), bias(index.vector(name+".bias",rows)) {}
    void apply(Workers& pool, const float* x, int n, float* result, bool add=false) const {
        pool.parallel(weight.rows,[&](int first,int last) {
            for (int r=first;r<last;++r) {
                const auto* w=weight.row(r);
                const float s=weight.scales[r], b=bias[r];
                for (int t=0;t<n;++t) {
                    const float y=s*dot(w,x+t*weight.cols,weight.cols)+b;
                    float& out=result[t*weight.rows+r];
                    out=add ? out+y : y;
                }
            }
        });
    }
};

struct Norm {
    Vec gain, shift;
    Norm(Index& index,const std::string& name)
        : gain(index.vector(name+".weight",D)),shift(index.vector(name+".bias",D)) {}
    void apply(const float* src,int n,float* dst) const {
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
          expand(index,prefix+".fc1",F,D),reduce(index,prefix+".fc2",D,F),
          norm(index,prefix+".final_layer_norm") {}
};

struct KV {
    Vec key,value;
    explicit KV(int slots) : key(slots*D), value(slots*D) {}
    void project(Workers& pool,const Attention& att,const float* src,int n,int start=0) {
        att.k.apply(pool,src,n,key.data()+start*D);
        att.v.apply(pool,src,n,value.data()+start*D);
    }
};

struct Scratch {
    Vec norm,q,att,wide;
    explicit Scratch(int n) : norm(n*D),q(n*D),att(n*D),wide(n*F) {}
    void attention(Workers& pool, const Attention& layer, Vec& x, int queries,
                   KV& kv, int keys, bool append) {
        layer.norm.apply(x.data(),queries,norm.data());
        layer.q.apply(pool,norm.data(),queries,q.data());
        if (append) kv.project(pool,layer,norm.data(),queries,keys-queries);
        // Full source attention or a single decoding position. Future
        // decoder tokens do not exist in the cache, so no mask is needed.
        for (int t=0;t<queries;++t) {
            for (int h=0;h<H;++h) {
                const float* query=q.data()+t*D+h*DH;
                float scores[maxTokens+2];
                float best=-std::numeric_limits<float>::infinity();
                for (int u=0;u<keys;++u) {
                    const float* k=kv.key.data()+u*D+h*DH;
                    float sum=0;
                    for (int i=0;i<DH;++i) sum+=query[i]*k[i];
                    scores[u]=sum*(1.f/8.f);
                    best=std::max(best,scores[u]);
                }
                float denominator=0;
                for (int u=0;u<keys;++u) {
                    scores[u]=std::exp(scores[u]-best);
                    denominator+=scores[u];
                }
                float* out=att.data()+t*D+h*DH;
                std::fill_n(out,DH,0.f);
                for (int u=0;u<keys;++u) {
                    const float s=scores[u]/denominator;
                    const float* val=kv.value.data()+u*D+h*DH;
                    for (int i=0;i<DH;++i) out[i]+=s*val[i];
                }
            }
        }
        layer.o.apply(pool,att.data(),queries,x.data(),true);
    }
    void feed(Workers& pool,const Layer& layer,Vec& x,int n) {
        layer.norm.apply(x.data(),n,norm.data());
        layer.expand.apply(pool,norm.data(),n,wide.data());
        for (int i=0;i<n*F;++i) wide[i]=std::max(0.f,wide[i]);
        layer.reduce.apply(pool,wide.data(),n,x.data(),true);
    }
};
} // namespace

struct ga_m2m {
    std::mutex busy;
    Mapping file;
    Matrix shared;
    Vec positions;
    std::vector<Layer> encoder,decoder;
    std::unique_ptr<Norm> encFinal,decFinal;
    Workers workers;

    ga_m2m(int fd,int64_t offset,int64_t len,unsigned threads)
        : file(fd,offset,len),positions((maxTokens+2)*D),workers(threads) {
        Index idx(file);
        shared=idx.matrix("model.shared.weight",V,D);
        for (int i=0;i<L;++i) {
            encoder.emplace_back(idx,"model.encoder.layers."+std::to_string(i),false);
            decoder.emplace_back(idx,"model.decoder.layers."+std::to_string(i),true);
        }
        encFinal.reset(new Norm(idx,"model.encoder.layer_norm"));
        decFinal.reset(new Norm(idx,"model.decoder.layer_norm"));
        idx.finish();
        for (int i=0;i<D/2;++i) {
            const double frequency=std::exp(-std::log(10000.)*i/(D/2-1));
            for (int t=0;t<maxTokens+2;++t) {
                const double phase=(pad+1+t)*frequency;
                positions[t*D+i]=static_cast<float>(std::sin(phase));
                positions[t*D+D/2+i]=static_cast<float>(std::cos(phase));
            }
        }
    }
    void embed(int token,int pos,float* x) const {
        const auto* row=shared.row(token);
        const auto scale=shared.scales[token]*32.f;
        for (int i=0;i<D;++i) x[i]=row[i]*scale+positions[pos*D+i];
    }
    int generate(const int32_t* src,int n,int target,int32_t* out,int cap) {
        std::lock_guard<std::mutex> lock(busy);
        std::vector<KV> self,cross;
        self.reserve(L);
        cross.reserve(L);
        {
            Vec hidden(n*D);
            for (int i=0;i<n;++i) embed(src[i],i,hidden.data()+i*D);
            KV kv(n);
            Scratch tmp(n);
            for (const auto& layer : encoder) {
                tmp.attention(workers,layer.self,hidden,n,kv,n,true);
                tmp.feed(workers,layer,hidden,n);
            }
            encFinal->apply(hidden.data(),n,hidden.data());
            for (const auto& layer : decoder) {
                cross.emplace_back(n);
                cross.back().project(workers,*layer.cross,hidden.data(),n);
            }
        }
        for (int i=0;i<L;++i) self.emplace_back(cap+2);
        Vec hidden(D),logits(V);
        Scratch tmp(1);
        int token=eos, emitted=0;
        for (int pos=0;pos<cap+2;++pos) {
            embed(token,pos,hidden.data());
            for (int i=0;i<L;++i) {
                const auto& layer=decoder[i];
                tmp.attention(workers,layer.self,hidden,1,self[i],pos+1,true);
                tmp.attention(workers,*layer.cross,hidden,1,cross[i],n,false);
                tmp.feed(workers,layer,hidden,1);
            }
            if (!pos) { token=target; continue; }
            decFinal->apply(hidden.data(),1,hidden.data());
            workers.parallel(V,[&](int begin,int end) {
                for (int r=begin;r<end;++r)
                    logits[r]=shared.scales[r]*dot(shared.row(r),hidden.data(),D);
            });
            const auto best=std::max_element(logits.begin(),logits.end());
            require(std::isfinite(*best),"non-finite decoder result");
            token=static_cast<int>(best-logits.begin());
            if (token==eos) return emitted;
            if (emitted==cap) break;
            out[emitted++]=token;
        }
        return GA_M2M_LIMIT;
    }
};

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
    message(err,err_cap,"");
    if (!model || !src || !out || !isLanguage(lang) || length<3 || length>maxTokens ||
        !cap || cap>maxTokens || !isLanguage(src[0]) || src[length-1]!=eos) {
        message(err,err_cap,"invalid length, language or EOS");
        return GA_M2M_INVALID;
    }
    for (size_t i=1;i+1<length;++i) {
        if (src[i]<3 || src[i]>=langBase) {
            message(err,err_cap,"invalid source token");
            return GA_M2M_INVALID;
        }
    }
    try {
        int result=model->generate(src,static_cast<int>(length),lang,out,static_cast<int>(cap));
        if (result==GA_M2M_LIMIT) message(err,err_cap,"generation limit reached");
        return result;
    } catch (const std::exception& ex) { message(err,err_cap,ex.what()); }
    catch (...) { message(err,err_cap,"inference failed"); }
    return GA_M2M_RUNTIME;
}
extern "C" void ga_m2m_close(ga_m2m* model) { delete model; }
