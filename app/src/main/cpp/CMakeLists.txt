# The phone's own speech recognition: transcribe.cpp, the C library the
# VoxCtrl desktop app's Cohere engine uses (through the transcribe-cpp 0.6
# crate), at the same release, built for the phone's CPU, and a small JNI
# layer for LocalEngine.kt. See docs/on-device.md.
cmake_minimum_required(VERSION 3.22.1)
project(voxkeys_local C CXX)

include(FetchContent)

# transcribe.cpp v0.6.0, pinned by commit: the same release as the desktop
# app's transcribe-cpp = "0.6" (crates/voxctrl-cohere-sidecar/Cargo.toml).
FetchContent_Declare(
    transcribe
    GIT_REPOSITORY https://github.com/handy-computer/transcribe.cpp.git
    GIT_TAG        fcdf11ce393741db1bf7a84c9d3b6d74c6684866 # v0.6.0
    GIT_SHALLOW    FALSE
)

# A static library inside our one shared library: no ggml to load beside it.
set(TRANSCRIBE_BUILD_SHARED   OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_BUILD_TOOLS    OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_INSTALL        OFF CACHE BOOL "" FORCE)
# CPU only. ggml's Vulkan backend on phone GPUs is not something to find out
# about inside a keyboard; see docs/on-device.md.
set(TRANSCRIBE_METAL          OFF CACHE BOOL "" FORCE)
set(TRANSCRIBE_VULKAN         OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE               OFF CACHE BOOL "" FORCE)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # ARMv8.2 with the dot-product and half-float instructions: every phone
    # core since about 2018 (Cortex-A55/A75 and later, so every Galaxy Z
    # Fold). The int8 dot product is what makes Q8_0 and K-quant models fast.
    # LocalEngine checks /proc/cpuinfo for them before loading this library.
    # i8mm is left out on purpose: ggml compiles tinyBLAS out when it is on.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
elseif(ANDROID_ABI STREQUAL "x86_64")
    # The emulator: a plain x86-64 floor, since it is only for screenshots and tests.
    set(TRANSCRIBE_X86_CONSERVATIVE ON CACHE BOOL "" FORCE)
endif()

FetchContent_MakeAvailable(transcribe)
# transcribe.cpp names its headers from CMAKE_SOURCE_DIR, which is this
# directory when it is built as part of another project; point at its own.
target_include_directories(transcribe PUBLIC ${transcribe_SOURCE_DIR}/include)

add_library(voxkeys_local SHARED voxkeys_local.cpp)
target_compile_features(voxkeys_local PRIVATE cxx_std_17)
target_link_libraries(voxkeys_local PRIVATE transcribe)
# 16 KB pages (Android 15+ devices may use them): required of native code for Play, harmless elsewhere.
target_link_options(voxkeys_local PRIVATE "-Wl,-z,max-page-size=16384")
