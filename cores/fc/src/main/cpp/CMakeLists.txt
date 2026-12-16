# SPDX-License-Identifier: GPL-3.0-only
cmake_minimum_required(VERSION 3.22.1)
project(ga_fc C)
get_filename_component(GA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
set(BINJ "${GA_ROOT}/third_party/binjnes/src")

add_library(ga_fc SHARED fc_core.c "${BINJ}/emulator.c")
target_include_directories(ga_fc PRIVATE "${GA_ROOT}/engine/abi/include" "${BINJ}")
target_compile_definitions(ga_fc PRIVATE NDEBUG)
if(CMAKE_C_COMPILER_ID MATCHES "Clang")
    target_compile_definitions(ga_fc PRIVATE BINJNES_CLANG)
else()
    target_compile_definitions(ga_fc PRIVATE BINJNES_GCC)
endif()
target_compile_options(ga_fc PRIVATE -std=gnu11 -O2 -fvisibility=hidden -fno-strict-aliasing
    -ffile-prefix-map=${GA_ROOT}=.)
set_source_files_properties(fc_core.c PROPERTIES COMPILE_OPTIONS "-Wall;-Wextra;-Werror;-Wno-unused-parameter")
target_link_libraries(ga_fc PRIVATE m)
target_link_options(ga_fc PRIVATE -Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,--exclude-libs,ALL)
