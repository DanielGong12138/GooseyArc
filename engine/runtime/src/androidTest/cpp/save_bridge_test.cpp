// SPDX-License-Identifier: GPL-3.0-only
// Standalone Android test binary. Exercise the real bridge with a failing JNI table,
// without exhausting device memory, loading a core, or opening any player files.
#include "../../main/cpp/jni_bridge.cpp"
#include <cstdio>
#include <cstdlib>

#define CHECK(x) do { if (!(x)) { std::fprintf(stderr, "FAIL line %d\n", __LINE__); std::exit(1); } } while (0)
#define BRIDGE(name) Java_xyz_goosegba_arc_engine_runtime_NativeBridge_native##name

namespace {
_jbyteArray array;
jbyte bytes[] = {1, 3, 5, 7};
enum class Fault { NoCopy, NoArray, NoRegion, None };
Fault fault = Fault::NoCopy;
bool pending = false;
int decodes, releases, allocations, copies, deleted, dataReads;
size_t length = sizeof(bytes);
}

int main() {
    JNINativeInterface table{};
    table.GetArrayLength = [](JNIEnv*, jarray a) -> jsize {
        CHECK(!pending && a == &array);
        return sizeof(bytes);
    };
    table.GetByteArrayElements = [](JNIEnv*, jbyteArray a, jboolean*) -> jbyte* {
        CHECK(!pending && a == &array);
        pending = fault == Fault::NoCopy;
        return pending ? nullptr : bytes;
    };
    table.ReleaseByteArrayElements = [](JNIEnv*, jbyteArray a, jbyte* p, jint mode) {
        CHECK(!pending && a == &array && p == bytes && mode == JNI_ABORT);
        ++releases;
    };
    table.NewByteArray = [](JNIEnv*, jsize n) -> jbyteArray {
        CHECK(!pending && n == sizeof(bytes));
        ++allocations;
        pending = fault == Fault::NoArray;
        return pending ? nullptr : &array;
    };
    table.SetByteArrayRegion = [](JNIEnv*, jbyteArray a, jsize first, jsize n, const jbyte* p) {
        CHECK(!pending && a == &array && first == 0 && n == sizeof(bytes) && p == bytes);
        ++copies;
        pending = fault == Fault::NoRegion;
    };
    table.ExceptionCheck = [](JNIEnv*) -> jboolean { return pending; };
    table.ExceptionClear = [](JNIEnv*) { pending = false; };
    table.DeleteLocalRef = [](JNIEnv*, jobject a) { CHECK(!pending && a == &array); ++deleted; };
    JNIEnv env{&table};
    ga_core_api api{};
    api.save_ram_size = [](ga_core*) { return length; };
    api.save_ram_data = [](ga_core*) { ++dataReads; return reinterpret_cast<const uint8_t*>(bytes); };
    api.save_ram_load = [](ga_core*, const uint8_t* p, size_t n) -> int {
        CHECK(!pending && p == reinterpret_cast<const uint8_t*>(bytes) && n == sizeof(bytes));
        ++decodes;
        return GA_OK;
    };
    api.state_load = [](ga_core*, const void* p, size_t n) -> int {
        CHECK(!pending && p == bytes && n == sizeof(bytes));
        ++decodes;
        return GA_OK;
    };
    Session s;
    s.api = &api;
    const auto h = reinterpret_cast<jlong>(&s);
    CHECK(BRIDGE(LoadState)(&env, nullptr, h, nullptr) == GA_ERR_INVALID);
    CHECK(BRIDGE(LoadSaveRam)(&env, nullptr, h, nullptr) == GA_ERR_INVALID);
    CHECK(BRIDGE(LoadState)(&env, nullptr, h, &array) == GA_ERR_NOMEM && !pending);
    CHECK(BRIDGE(LoadSaveRam)(&env, nullptr, h, &array) == GA_ERR_NOMEM && !pending);
    CHECK(!decodes && !releases);
    length = static_cast<size_t>(INT32_MAX) + 1;
    CHECK(!BRIDGE(SaveRam)(&env, nullptr, h) && !dataReads && !allocations);
    length = sizeof(bytes);
    fault = Fault::NoArray;
    CHECK(!BRIDGE(SaveRam)(&env, nullptr, h) && !pending && !copies && !deleted);
    fault = Fault::NoRegion;
    CHECK(!BRIDGE(SaveRam)(&env, nullptr, h) && !pending && deleted == 1);
    fault = Fault::None;
    CHECK(BRIDGE(LoadState)(&env, nullptr, h, &array) == GA_OK);
    CHECK(BRIDGE(LoadSaveRam)(&env, nullptr, h, &array) == GA_OK);
    CHECK(decodes == 2 && releases == 2);
    CHECK(BRIDGE(SaveRam)(&env, nullptr, h) == &array && !pending);
    CHECK(allocations == 3 && copies == 2 && deleted == 1);
    std::puts("PASS null-input,copy-failure,oversize,allocation-failure,region-failure,retry");
    return 0;
}
