# libvoxneutts.so: Neuphonic's NeuTTS runtime and a small JNI layer for
# NeuVoice.kt, in one library that exports only the JNI functions, so its ggml
# never meets the one in libvoxkeys_local.so. Built by build.sh; see
# docs/on-device.md, "NeuTTS (experimental)".
cmake_minimum_required(VERSION 3.20)
project(voxneutts C CXX)

set(NEUTTS_DIR "" CACHE PATH "the neutts repository, at the commit in build.sh")
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# No usage reports: compiled out, with nowhere to send them.
set(NEUTTS_TELEMETRY_DEFAULT "-1" CACHE STRING "" FORCE)
set(NEUTTS_TELEMETRY_URL "" CACHE STRING "" FORCE)
# Chinese adds 14 MB of data and Japanese a 107 MB dictionary: not offered.
set(NEUTTS_CHINESE OFF CACHE BOOL "" FORCE)
set(NEUTTS_JAPANESE OFF CACHE BOOL "" FORCE)
set(NEUTTS_CLI OFF CACHE BOOL "" FORCE)
set(NEUTTS_SHARED OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)

add_subdirectory(${NEUTTS_DIR}/runtime neutts EXCLUDE_FROM_ALL)

add_library(voxneutts SHARED voxneutts.cpp)
target_compile_features(voxneutts PRIVATE cxx_std_17)
target_link_libraries(voxneutts PRIVATE neutts)
target_link_options(voxneutts PRIVATE
    "LINKER:--version-script=${CMAKE_CURRENT_SOURCE_DIR}/voxneutts.map" "LINKER:--gc-sections"
    # 16 KB pages, as for the other native libraries.
    "LINKER:-z,max-page-size=16384")
if(ANDROID)
    target_link_libraries(voxneutts PRIVATE log)
else()
    find_package(JNI REQUIRED) # a computer's build, for trying the layer without a phone
    target_include_directories(voxneutts PRIVATE ${JNI_INCLUDE_DIRS})
endif()
