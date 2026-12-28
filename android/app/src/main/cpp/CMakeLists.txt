# Builds whisper.cpp (speech recognition) and its small bridge to Kotlin.
cmake_minimum_required(VERSION 3.22)
project(daellu LANGUAGES C CXX)

include(FetchContent)
FetchContent_Declare(whisper
    GIT_REPOSITORY https://github.com/ggml-org/whisper.cpp
    GIT_TAG 96ec4d9823e9d0211944172da35f9f29134af990) # v1.9.6

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # Without these instructions Whisper is several times slower. Phones have had them since about 2018.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(GGML_SSE42 ON CACHE BOOL "" FORCE) # the emulator
endif()
FetchContent_MakeAvailable(whisper)

add_library(daellu SHARED whisper_jni.cpp)
target_compile_features(daellu PRIVATE cxx_std_17)
target_link_libraries(daellu PRIVATE whisper)
if(ANDROID)
    target_link_libraries(daellu PRIVATE log)
    target_link_options(daellu PRIVATE "-Wl,-z,max-page-size=16384")
endif()
