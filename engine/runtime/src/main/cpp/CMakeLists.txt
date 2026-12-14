# SPDX-License-Identifier: GPL-3.0-only
cmake_minimum_required(VERSION 3.22.1)
project(ga_runtime CXX)

add_library(ga_runtime SHARED jni_bridge.cpp core_loader.cpp translation_jni.cpp ga_m2m.cpp braille_jni.cpp)
set_source_files_properties(ga_m2m.cpp braille_jni.cpp PROPERTIES COMPILE_OPTIONS "-O3;-fexceptions")
# D-127: ABI compatibility probe for device tests only; never in a release library
if(CMAKE_BUILD_TYPE STREQUAL "Debug")
  target_sources(ga_runtime PRIVATE abi_probe.cpp)
endif()
target_include_directories(ga_runtime PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../../../abi/include)
target_compile_options(ga_runtime PRIVATE -Wall -Wextra -Werror -ffile-prefix-map=${CMAKE_SOURCE_DIR}=.)
target_link_options(ga_runtime PRIVATE -Wl,-z,max-page-size=16384 -Wl,--build-id=none)
target_link_libraries(ga_runtime PRIVATE dl log)
