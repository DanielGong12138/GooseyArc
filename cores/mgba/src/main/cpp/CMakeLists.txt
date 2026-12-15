# SPDX-License-Identifier: GPL-3.0-only
# libga_mgba.so: GooseyArc adapter (mgba_core.c, GPL-3.0-only) + upstream mGBA 0.10.5 sources (MPL-2.0,
# third_party/mgba, unmodified) + the two upstream-bundled helpers it needs (blip_buf LGPL-2.1-or-later,
# inih BSD-3-Clause). Built with the project NDK; no other library, no BIOS, no ROM.
cmake_minimum_required(VERSION 3.22.1)
project(ga_mgba C)

# Normalised so that -ffile-prefix-map matches the paths the compiler sees (assert() embeds __FILE__): the
# library must not depend on where the source tree is checked out (reproducible build, corresponding source).
get_filename_component(GA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
set(M ${GA_ROOT}/third_party/mgba)

set(MGBA_SRC
    # core (src/core/CMakeLists.txt SOURCE_FILES without thread.c / library.c)
    ${M}/src/core/lockstep.c ${M}/src/gb/sio/lockstep.c ${M}/src/gba/sio/lockstep.c
    ${M}/src/core/bitmap-cache.c ${M}/src/core/cache-set.c ${M}/src/core/cheats.c ${M}/src/core/config.c
    ${M}/src/core/core.c ${M}/src/core/directories.c ${M}/src/core/input.c ${M}/src/core/interface.c
    ${M}/src/core/log.c ${M}/src/core/map-cache.c ${M}/src/core/mem-search.c ${M}/src/core/rewind.c
    ${M}/src/core/serialize.c ${M}/src/core/sync.c ${M}/src/core/tile-cache.c ${M}/src/core/timing.c
    # sm83 + gb
    ${M}/src/sm83/decoder.c ${M}/src/sm83/isa-sm83.c ${M}/src/sm83/sm83.c
    ${M}/src/gb/audio.c ${M}/src/gb/cheats.c ${M}/src/gb/core.c ${M}/src/gb/gb.c ${M}/src/gb/input.c ${M}/src/gb/io.c
    ${M}/src/gb/mbc.c ${M}/src/gb/memory.c ${M}/src/gb/overrides.c ${M}/src/gb/serialize.c ${M}/src/gb/renderers/cache-set.c
    ${M}/src/gb/renderers/software.c ${M}/src/gb/sio.c ${M}/src/gb/timer.c ${M}/src/gb/video.c
    # arm + gba
    ${M}/src/arm/arm.c ${M}/src/arm/decoder-arm.c ${M}/src/arm/decoder.c ${M}/src/arm/decoder-thumb.c ${M}/src/arm/isa-arm.c ${M}/src/arm/isa-thumb.c
    ${M}/src/gba/audio.c ${M}/src/gba/bios.c ${M}/src/gba/cart/ereader.c ${M}/src/gba/cart/gpio.c ${M}/src/gba/cart/matrix.c
    ${M}/src/gba/cart/vfame.c ${M}/src/gba/cheats.c ${M}/src/gba/cheats/codebreaker.c ${M}/src/gba/cheats/gameshark.c
    ${M}/src/gba/cheats/parv3.c ${M}/src/gba/core.c ${M}/src/gba/dma.c ${M}/src/gba/gba.c ${M}/src/gba/hle-bios.c ${M}/src/gba/input.c
    ${M}/src/gba/io.c ${M}/src/gba/memory.c ${M}/src/gba/overrides.c ${M}/src/gba/renderers/cache-set.c ${M}/src/gba/renderers/common.c
    ${M}/src/gba/renderers/software-bg.c ${M}/src/gba/renderers/software-mode0.c ${M}/src/gba/renderers/software-obj.c
    ${M}/src/gba/renderers/video-software.c ${M}/src/gba/savedata.c ${M}/src/gba/serialize.c ${M}/src/gba/sharkport.c ${M}/src/gba/sio.c
    ${M}/src/gba/sio/gbp.c ${M}/src/gba/sio/joybus.c ${M}/src/gba/timer.c ${M}/src/gba/video.c
    # util (BASE_SOURCE_FILES + what the cores use) and the in-memory / fd VFiles
    ${M}/src/util/circle-buffer.c ${M}/src/util/configuration.c ${M}/src/util/crc32.c ${M}/src/util/formatting.c ${M}/src/util/gbk-table.c
    ${M}/src/util/hash.c ${M}/src/util/string.c ${M}/src/util/table.c ${M}/src/util/vfs.c ${M}/src/util/patch.c ${M}/src/util/patch-fast.c
    ${M}/src/util/patch-ips.c ${M}/src/util/patch-ups.c ${M}/src/util/text-codec.c ${M}/src/util/vfs/vfs-mem.c ${M}/src/util/vfs/vfs-fd.c
    ${M}/src/util/vfs/vfs-dirent.c
    ${M}/src/feature/video-logger.c ${M}/src/gb/extra/proxy.c ${M}/src/gba/extra/proxy.c ${M}/src/gba/extra/audio-mixer.c
    ${M}/src/platform/posix/memory.c
    ${M}/src/third-party/blip_buf/blip_buf.c ${M}/src/third-party/inih/ini.c
)

add_library(ga_mgba SHARED mgba_core.c version.c ${MGBA_SRC})
target_include_directories(ga_mgba PRIVATE ${GA_ROOT}/engine/abi/include ${M}/include ${M}/src ${M}/src/third-party/inih)
target_compile_definitions(ga_mgba PRIVATE GA_LOCAL_LINK M_CORE_GB M_CORE_GBA DISABLE_THREADING HAVE_LOCALE HAVE_LOCALTIME_R HAVE_STRDUP HAVE_STRNDUP _GNU_SOURCE
    "BUILD_STATIC" "MGBA_STANDALONE")
# Upstream code is compiled as it is: its own warnings are not ours to fix, so -Werror stays on the adapter only.
target_compile_options(ga_mgba PRIVATE -std=gnu11 -O2 -fvisibility=hidden -w -ffile-prefix-map=${GA_ROOT}=.)
set_source_files_properties(mgba_core.c PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror;-Wno-unused-parameter")
target_link_libraries(ga_mgba PRIVATE log m)
# 16 KB page compatibility (FUNCTIONAL_SPEC §22.1); reproducible output.
target_link_options(ga_mgba PRIVATE -Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,--exclude-libs,ALL)
