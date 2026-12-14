// SPDX-License-Identifier: GPL-3.0-only
// GABRL001. Fixed geometry, channel-last convolution, channel-first dense input.
#include <algorithm>
#include <cmath>
#include <cstring>
#include <memory>
#include <new>
#ifndef BRAILLE_HOST
#include <jni.h>
#endif

namespace {
struct Workspace {
    float a[32*32*24], b[32*32*24];

    template<int C, int K, int H, bool Pool>
    static void conv(const float*& weights, const float* input, float* output) {
        constexpr int n = H - 2;
        const float* bias = weights + 25*C*K;
        for (int y = 0; y < n; ++y) for (int x = 0; x < n; ++x) {
            float sums[K];
            std::copy_n(bias, K, sums);
            for (int j = std::max(0,1-y); j < std::min(5,H+1-y); ++j) {
                int lo = std::max(0,1-x);
                int hi = std::min(5,H+1-x);
                const float* row = input + ((y+j-1)*H+x+lo-1)*C;
                const float* f = weights + (5*j+lo)*C*K;
                for (int k = 0; k < (hi-lo)*C; ++k, f+=K) {
                    for (int t = 0; t < K; ++t) sums[t] += f[t] * row[k];
                }
            }
            int index = Pool ? (y/2)*(n/2)+x/2 : y*n+x;
            float* target = output + index*K;
            for (int t = 0; t < K; ++t) {
                target[t] = Pool && ((x|y)&1) ? std::max(target[t],sums[t]) : sums[t];
            }
        }
        // tanh is monotone, so pool before activation.
        for (int i = 0; i < n*n*K/(Pool?4:1); ++i) output[i] = std::tanh(output[i]);
        weights = bias+K;
    }

    int classify(const float* p, const unsigned char* cell) {
        for (int i=0; i<1024; ++i) a[3*i]=a[3*i+1]=a[3*i+2]=cell[i]/255.f;
        conv<3,24,32,false>(p,a,b);
        conv<24,24,30,true>(p,b,a);
        conv<24,48,14,false>(p,a,b);
        conv<48,48,12,true>(p,b,a);
        std::copy_n(p + 1200*115, 115, b);
        for (int i=0; i<1200; ++i,p+=115) {
            float v = a[(i%25)*48 + i/25];
            for (int j=0; j<115; ++j) b[j] += p[j]*v;
        }
        p+=115;
        for (int j=0; j<115; ++j) b[j]=std::tanh(b[j]);
        int bits=0;
        for (int i=0; i<6; ++i) {
            float z=p[115*6+i];
            for (int j=0; j<115; ++j) z+=p[6*j+i]*b[j];
            if (!std::isfinite(z) || std::abs(z)<0.4f) return -1;
            if (z>0) bits|=1<<i;
        }
        return bits;
    }
};
}
#ifndef BRAILLE_HOST
extern "C" JNIEXPORT jintArray JNICALL
Java_xyz_goosegba_arc_feature_game_BrailleDots_classify(JNIEnv* env, jobject, jobject model, jbyteArray cells) {
    if (!model || !cells || env->GetDirectBufferCapacity(model)!=966228) return nullptr;
    auto bytes=static_cast<const unsigned char*>(env->GetDirectBufferAddress(model));
    if (!bytes || std::memcmp(bytes,"GABRL001",8)) return nullptr;
    int len=env->GetArrayLength(cells);
    if (len<1024 || len>16*1024 || len%1024) return nullptr;
    std::unique_ptr<Workspace> work(new(std::nothrow) Workspace);
    if (!work) return nullptr;
    jint values[16];
    unsigned char tile[1024];
    for (int i=0; i<len/1024; ++i) {
        env->GetByteArrayRegion(cells,i*1024,1024,reinterpret_cast<jbyte*>(tile));
        if (env->ExceptionCheck()) return nullptr;
        values[i]=work->classify(reinterpret_cast<const float*>(bytes+8),tile);
    }
    auto result=env->NewIntArray(len/1024);
    if (result) env->SetIntArrayRegion(result,0,len/1024,values);
    return result;
}
#endif
