# SPDX-License-Identifier: AGPL-3.0-or-later
# libparadee.so for Android (arm64-v8a, x86_64): the voice engine and the English phonemizer (g2p*). The engine is compiled once per
# instruction set and chosen at run time.
cmake_minimum_required(VERSION 3.22)
project(paradee LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

function(paradee_variant name half)                                          # name, half precision?, extra compiler flags...
  add_library(paradee_${name} OBJECT src/engine.cpp src/qgemm.cpp)
  target_compile_definitions(paradee_${name} PRIVATE PRD_NS=prd_${name} PRD_FP16=${half})
  target_compile_options(paradee_${name} PRIVATE -O3 -ffp-contract=fast -fno-math-errno -fvisibility=hidden -ffunction-sections -fdata-sections -Wno-deprecated-builtins -Wno-psabi ${ARGN})
  set_target_properties(paradee_${name} PROPERTIES POSITION_INDEPENDENT_CODE ON)
  target_sources(paradee PRIVATE $<TARGET_OBJECTS:paradee_${name}>)
endfunction()

add_library(paradee SHARED src/weights.cpp src/api.cpp src/stretch.cpp paradee_jni.cpp
  src/g2p.cpp src/g2p_text.cpp src/g2p_tokenizer.cpp src/g2p_lexicon.cpp src/g2p_networks.cpp g2p_jni.cpp)
target_include_directories(paradee PUBLIC include)
target_compile_options(paradee PRIVATE -O2 -fvisibility=hidden -ffunction-sections -fdata-sections)
set_source_files_properties(src/g2p_networks.cpp PROPERTIES COMPILE_OPTIONS "-O3;-ffp-contract=off")   # the same rounding, so the same phonemes, on every CPU
set_source_files_properties(src/stretch.cpp PROPERTIES COMPILE_OPTIONS "-O3;-ffast-math")
target_link_options(paradee PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384)
paradee_variant(f32 0)
if (CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
  # Keep this order: of the inline library functions that every object carries, the linker keeps the first, plainest one.
  paradee_variant(fp16 1 -march=armv8.2-a+fp16)
endif()
