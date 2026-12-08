cmake_minimum_required(VERSION 3.22.1)
project(caption C CXX)

# Live captions: whisper.cpp (vendored, MIT, see whisper.cpp/LICENSE) on the CPU only.
set(CMAKE_CXX_STANDARD 17)
set(WHISPER_DIR ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp)

set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GGML_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

if (ANDROID_ABI STREQUAL "arm64-v8a")
    # One CPU backend per ARM generation (ARMv8.0 for old TV boxes ... ARMv9 for new
    # phones), each a small .so; the best one for the device is picked at runtime.
    set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
    set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
    set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
endif()

if (NOT CMAKE_BUILD_TYPE STREQUAL "Debug")
    add_compile_options(-O3 -ffunction-sections -fdata-sections)
endif()

add_subdirectory(${WHISPER_DIR}/ggml ggml)

add_library(whisper_core STATIC ${WHISPER_DIR}/src/whisper.cpp)
target_include_directories(whisper_core PUBLIC ${WHISPER_DIR}/include ${WHISPER_DIR}/src)
target_compile_definitions(whisper_core PRIVATE WHISPER_VERSION="1.8.5")
target_link_libraries(whisper_core PUBLIC ggml)
set_target_properties(whisper_core PROPERTIES POSITION_INDEPENDENT_CODE ON)

if (ANDROID)
    add_library(caption SHARED caption_core.cpp caption_jni.cpp)
    find_library(LOG_LIB log)
    target_link_libraries(caption PRIVATE whisper_core ${LOG_LIB})
    target_link_options(caption PRIVATE -Wl,--gc-sections -Wl,-z,max-page-size=16384)
    if (GGML_BACKEND_DL)
        target_compile_definitions(caption PRIVATE CC_BACKEND_DL)
    endif()
else()
    # Host builds for testing only (not part of the app): a benchmark tool and the JNI
    # library for the JVM end-to-end test (CaptionNativeTest, needs -Dcaption.model=...).
    add_executable(caption_bench caption_core.cpp tools/caption_bench.cpp)
    target_include_directories(caption_bench PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_link_libraries(caption_bench PRIVATE whisper_core)
    find_package(JNI QUIET)
    if (JNI_FOUND)
        add_library(caption SHARED caption_core.cpp caption_jni.cpp)
        target_include_directories(caption PRIVATE ${JNI_INCLUDE_DIRS})
        target_link_libraries(caption PRIVATE whisper_core)
    endif()
endif()

