# Copyright 2026 OpenAndroidAssistant contributors
# SPDX-License-Identifier: AGPL-3.0-or-later

# libomni.so: omni.cpp and everything it needs from llama.cpp, in one library.
# Our changes to llama.cpp: llama/ has the files we add, such as the kernels for each family of GPUs, where they go in its
# source, and patches/ has the changes to its own files.
# To work on llama.cpp itself, pass -Poaa.llama=<checkout with both applied> to Gradle.
cmake_minimum_required(VERSION 3.24)
project(omni LANGUAGES C CXX)

include(FetchContent)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# When our changes change, everything made from the source before starts over.
set(patch ${CMAKE_CURRENT_SOURCE_DIR}/patches/llama.patch)
file(GLOB_RECURSE added CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/llama/*)
set(changes "")
foreach (file ${patch} ${added})
  file(SHA256 ${file} hash)
  string(APPEND changes "${file} ${hash}\n")
  set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS ${file})
endforeach()
string(SHA256 changes "${changes}")
set(llama ${CMAKE_CURRENT_BINARY_DIR}/llama)
set(previous "")
if (EXISTS ${llama}.changes)
  file(READ ${llama}.changes previous)
endif()
if (NOT previous STREQUAL changes)
  file(REMOVE_RECURSE ${llama} ${llama}-subbuild ${llama}-build ${CMAKE_BINARY_DIR}/vk-shaderc)
endif()
FetchContent_Declare(llama
  URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/868803eb50d0c014f8c68a6ab94a877e90920416 # b13665
  URL_HASH SHA256=fb93bc67e2c5ef7363c25d55eedf22292b6bd9eeb074feb5720b2b48c736f22c
  PATCH_COMMAND patch -p1 -i ${patch}
  COMMAND ${CMAKE_COMMAND} -E copy_directory ${CMAKE_CURRENT_SOURCE_DIR}/llama .
  SOURCE_DIR ${llama}
  SUBBUILD_DIR ${llama}-subbuild
  BINARY_DIR ${llama}-build
  EXCLUDE_FROM_ALL)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)

if (ANDROID_ABI STREQUAL "arm64-v8a")
  # Any phone fast enough for the model has dot products and fp16; OmniChatModel checks before it loads this.
  set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
  set(OMNI_GPU ON)
elseif (NOT ANDROID)
  set(OMNI_GPU ON)
endif()

if (OMNI_GPU)
  # The NDK has the Vulkan loader but only the C headers.
  FetchContent_Declare(vulkan_headers
    URL https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/b32b336a4e540ca06c830c48deee337b6f5bca20 # v1.4.372
    URL_HASH SHA256=6a439d5357cafce3d9bb9a6a0d1be6345983a5cd7eca43c693d18130bcf60bf3
    SOURCE_SUBDIR none)
  FetchContent_Declare(spirv_headers
    URL https://codeload.github.com/KhronosGroup/SPIRV-Headers/tar.gz/ce4f29cd5a7b810166292fcf2bb0f7fb9918c60e
    URL_HASH SHA256=afe2249c7e7245a5081d7f44f35abbbba72b3fb81d4fae12ed66fa620e5f50de
    SOURCE_SUBDIR none)
  FetchContent_MakeAvailable(vulkan_headers spirv_headers)
  include_directories(BEFORE SYSTEM ${vulkan_headers_SOURCE_DIR}/include ${spirv_headers_SOURCE_DIR}/include)
  set(Vulkan_INCLUDE_DIR ${vulkan_headers_SOURCE_DIR}/include CACHE PATH "" FORCE)
  set(GGML_VULKAN ON CACHE BOOL "" FORCE)
endif()

FetchContent_MakeAvailable(llama)
file(WRITE ${llama}.changes ${changes})

add_library(omni SHARED omni.cpp)
target_link_libraries(omni PRIVATE llama mtmd)
if (ANDROID)
  target_link_libraries(omni PRIVATE android log)
else()
  find_package(JNI REQUIRED)
  target_include_directories(omni PRIVATE ${JNI_INCLUDE_DIRS})
endif()
target_link_options(omni PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)

# libparadee.so, the voice.
add_subdirectory(paradee)
