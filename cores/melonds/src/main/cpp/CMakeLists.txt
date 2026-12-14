# SPDX-License-Identifier: GPL-3.0-only
# libga_melonds.so: GooseyArc adapter (melonds_core.cpp, GPL-3.0-only) + melonDS 1.1 (GPL-3.0-or-later,
# third_party/melonds, S2-patched: GOOSEYARC_MODIFICATIONS.md) + its bundled teakra (MIT), blip-buf (LGPL-2.1-or-later),
# fatfs, sha1, tiny-AES-c, xxhash. Nintendo DS mode only: interpreter (JIT_ENABLED is never defined and no JIT source is
# compiled), software renderer (no OpenGL), no GDB stub, no Qt front-end. FreeBIOS + generated firmware; no BIOS, no
# firmware file, no ROM. Symbol isolation as in the D-132 prototype: hidden visibility, version script exporting only
# ga_core_get_api, --exclude-libs,ALL, section GC; 16 KB pages; reproducible (prefix maps, no build id).
cmake_minimum_required(VERSION 3.22.1)
project(ga_melonds C CXX)

# Host RAM is shared with running emulators (16 GB): at most 6 compiler processes at a time, whatever ninja -j says.
set_property(GLOBAL PROPERTY JOB_POOLS ga_melonds_compile=6 ga_melonds_link=1)
set(CMAKE_JOB_POOL_COMPILE ga_melonds_compile)
set(CMAKE_JOB_POOL_LINK ga_melonds_link)

get_filename_component(GA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
set(S ${GA_ROOT}/third_party/melonds/src)

set(melonDS_VERSION "1.1")
set(melonDS_HOMEPAGE_URL "https://melonds.kuribo64.net")
set(MELONDS_VERSION_SUFFIX "")
configure_file(${S}/version.h.in ${CMAKE_CURRENT_BINARY_DIR}/gen/version.h)

# Nintendo DS part of upstream target `core` (src/CMakeLists.txt), interpreter only.
set(NDS_SRC
    ARCodeFile.cpp ARDatabaseDAT.cpp AREngine.cpp ARM.cpp ARMInterpreter.cpp ARMInterpreter_ALU.cpp
    ARMInterpreter_Branch.cpp ARMInterpreter_LoadStore.cpp CP15.cpp CRC32.cpp DMA.cpp DMA_Timings.cpp
    FATIO.cpp FATStorage.cpp GBACart.cpp GBACartMotionPak.cpp GPU.cpp GPU2D.cpp
    GPU2D_Soft.cpp GPU3D.cpp GPU3D_Soft.cpp GPU3D_Texcache.cpp Mic.cpp NDS.cpp NDSCart.cpp NDSCartR4.cpp
    ROMList.cpp FreeBIOS.cpp RTC.cpp Savestate.cpp SPI.cpp SPI_Firmware.cpp SPU.cpp Utils.cpp Wifi.cpp WifiAP.cpp
    fatfs/ff.c fatfs/ffsystem.c fatfs/ffunicode.c
    sha1/sha1.c tiny-AES-c/aes.c xxhash/xxhash.c)
# DSi files the DS classes still link against (no upstream switch, DSI_KEYS_REPORT §8.1). Never constructed: the adapter
# builds melonDS::NDS only; their key constants are zeroed (S2) and checked by tools/scan_dsi_constants.py.
set(DSI_SRC
    DSi.cpp DSi_AES.cpp DSi_Camera.cpp DSi_DSP.cpp DSi_I2C.cpp DSi_I2S.cpp DSi_NAND.cpp DSi_NDMA.cpp DSi_NWifi.cpp
    DSi_SD.cpp DSi_SPI_TSC.cpp
    DSP_HLE/UcodeBase.cpp DSP_HLE/AACUcode.cpp DSP_HLE/G711Ucode.cpp DSP_HLE/GraphicsUcode.cpp)
set(BLIP_SRC blip-buf/blip_buf.c)
set(TEAKRA_SRC ahbm.cpp apbp.cpp btdmp.cpp disassembler.cpp dma.cpp timer.cpp memory_interface.cpp mmio.cpp
    parser.cpp processor.cpp teakra.cpp)
list(TRANSFORM NDS_SRC PREPEND ${S}/)
list(TRANSFORM DSI_SRC PREPEND ${S}/)
list(TRANSFORM BLIP_SRC PREPEND ${S}/)
list(TRANSFORM TEAKRA_SRC PREPEND ${S}/teakra/src/)

foreach(_f ${NDS_SRC} ${DSI_SRC})
    if(_f MATCHES "ARMJIT|dolphin/|ARM_InstrInfo|GDBStub|OpenGL|Compute")
        message(FATAL_ERROR "NOJIT_GUARD: excluded source in list: ${_f}")
    endif()
endforeach()

if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    set(GA_ARCH ARCHITECTURE_ARM64=1)
elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "x86_64")
    set(GA_ARCH ARCHITECTURE_x86_64=1)
else()
    set(GA_ARCH)
endif()

set(GA_REPRO -ffile-prefix-map=${GA_ROOT}=. -ffile-prefix-map=${CMAKE_CURRENT_BINARY_DIR}=build
    -ffile-prefix-map=${CMAKE_ANDROID_NDK}=ndk)
set(GA_SECT -ffunction-sections -fdata-sections)
set(GA_VIS_C -fvisibility=hidden)
set(GA_VIS_CXX -fvisibility=hidden -fvisibility-inlines-hidden)

# Upstream code is compiled as it is (-w): its warnings are not ours to fix; -Werror stays on the adapter only.
add_library(ga_melonds_teakra STATIC ${TEAKRA_SRC})
target_include_directories(ga_melonds_teakra PUBLIC ${S}/teakra/include PRIVATE ${S}/teakra/src)
set_target_properties(ga_melonds_teakra PROPERTIES CXX_STANDARD 17 CXX_STANDARD_REQUIRED ON CXX_EXTENSIONS OFF
    POSITION_INDEPENDENT_CODE ON)
target_compile_options(ga_melonds_teakra PRIVATE -O2 -w ${GA_REPRO} ${GA_SECT} ${GA_VIS_CXX})

add_library(ga_melonds SHARED melonds_core.cpp ${NDS_SRC} ${DSI_SRC} ${BLIP_SRC})
set_target_properties(ga_melonds PROPERTIES C_STANDARD 11 C_STANDARD_REQUIRED ON CXX_STANDARD 17 CXX_STANDARD_REQUIRED ON
    CXX_EXTENSIONS OFF POSITION_INDEPENDENT_CODE ON)
target_include_directories(ga_melonds PRIVATE ${GA_ROOT}/engine/abi/include ${S} ${CMAKE_CURRENT_BINARY_DIR}/gen
    ${S}/teakra/include)
target_compile_definitions(ga_melonds PRIVATE ${GA_ARCH})   # NOTE: never JIT_ENABLED, never OGLRENDERER_ENABLED, never GDBSTUB_ENABLED
target_compile_options(ga_melonds PRIVATE -fwrapv -O2 -w ${GA_REPRO} ${GA_SECT}
    $<$<COMPILE_LANGUAGE:CXX>:-Wno-invalid-offsetof>
    $<$<COMPILE_LANGUAGE:C>:${GA_VIS_C}> $<$<COMPILE_LANGUAGE:CXX>:${GA_VIS_CXX}>)
set_source_files_properties(melonds_core.cpp PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror;-Wno-unused-parameter")
get_target_property(_defs ga_melonds COMPILE_DEFINITIONS)
string(FIND "${_defs};${CMAKE_C_FLAGS};${CMAKE_CXX_FLAGS}" "JIT_ENABLED" _jit)
if(NOT _jit EQUAL -1)
    message(FATAL_ERROR "NOJIT_GUARD: JIT_ENABLED found")
endif()
target_link_libraries(ga_melonds PRIVATE ga_melonds_teakra log m)
target_link_options(ga_melonds PRIVATE -Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,--exclude-libs,ALL
    -Wl,--gc-sections -Wl,--no-undefined -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/ga_core.ver)
set_property(TARGET ga_melonds APPEND PROPERTY LINK_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/ga_core.ver)
