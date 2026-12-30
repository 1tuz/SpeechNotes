cmake_minimum_required(VERSION 3.22.1)
project(speechnotes_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Shared cross-platform speaker clustering core; JNI is only the Android adapter.
add_library(speaker_cluster_jni SHARED diarization/speaker_cluster.cpp diarization/speaker_cluster_jni.cpp)
target_compile_options(speaker_cluster_jni PRIVATE -Wall -Wextra -Werror)

# ---- Speech recognition: tinyasr JNI over the pinned static Rust library ----
if(DEFINED TINYASR_STATIC_LIBRARY)
    if(NOT EXISTS "${TINYASR_STATIC_LIBRARY}")
        message(FATAL_ERROR "TINYASR_STATIC_LIBRARY must point to a built libtinyasr.a")
    endif()
    if(NOT DEFINED TINYASR_INCLUDE_DIR OR NOT EXISTS "${TINYASR_INCLUDE_DIR}/tinyasr.h")
        message(FATAL_ERROR "TINYASR_INCLUDE_DIR must contain the pinned tinyasr.h")
    endif()
    if(NOT EXISTS "${TINYASR_INCLUDE_DIR}/tinylid.h")
        message(FATAL_ERROR "TINYASR_INCLUDE_DIR must also contain tinylid.h; rerun native/telegram-tinyasr-probe/build-arm64.sh")
    endif()

    add_library(tinyasr_jni SHARED tinyasr_jni.cpp)
    target_compile_features(tinyasr_jni PRIVATE cxx_std_17)
    target_compile_options(tinyasr_jni PRIVATE -Wall -Wextra -Werror)
    target_include_directories(tinyasr_jni PRIVATE "${TINYASR_INCLUDE_DIR}")
    target_link_libraries(tinyasr_jni PRIVATE "${TINYASR_STATIC_LIBRARY}" android log m dl)
endif()

# ---- Text recognition: PP-OCRv5 on ncnn + OpenCV Mobile, CPU only ----
# The archives come from native/droidocr-ncnn/fetch-libs.sh. They are compiled with
# -ffunction-sections, so --gc-sections keeps only what this pipeline calls.
if(DEFINED OCR_NCNN_DIR)
    if(NOT EXISTS "${OCR_NCNN_DIR}/lib/libncnn.a")
        message(FATAL_ERROR "OCR_NCNN_DIR must contain lib/libncnn.a (run native/droidocr-ncnn/fetch-libs.sh)")
    endif()
    if(NOT DEFINED OCR_OPENCV_DIR OR NOT EXISTS "${OCR_OPENCV_DIR}/lib/libopencv_core.a")
        message(FATAL_ERROR "OCR_OPENCV_DIR must contain lib/libopencv_core.a (run native/droidocr-ncnn/fetch-libs.sh)")
    endif()

    add_library(ocr_jni SHARED ocr/ppocrv5.cpp ocr/ocr_jni.cpp)
    target_compile_features(ocr_jni PRIVATE cxx_std_17)
    target_compile_options(ocr_jni PRIVATE
        -Wall -Wextra -Werror
        -fvisibility=hidden -fvisibility-inlines-hidden
        -ffunction-sections -fdata-sections
        -fopenmp)
    # SYSTEM: warnings inside the third-party headers are not ours to fix.
    target_include_directories(ocr_jni SYSTEM PRIVATE
        "${OCR_NCNN_DIR}/include/ncnn"
        "${OCR_OPENCV_DIR}/include")
    target_link_options(ocr_jni PRIVATE
        -Wl,--gc-sections
        -Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/ocr/exports.map)
    target_link_libraries(ocr_jni PRIVATE
        "${OCR_NCNN_DIR}/lib/libncnn.a"
        "${OCR_OPENCV_DIR}/lib/libopencv_imgproc.a"
        "${OCR_OPENCV_DIR}/lib/libopencv_core.a"
        "${OCR_OPENCV_DIR}/lib/libkleidicv_hal.a"
        "${OCR_OPENCV_DIR}/lib/libkleidicv.a"
        "${OCR_OPENCV_DIR}/lib/libkleidicv_thread.a"
        -fopenmp -static-openmp
        android log jnigraphics m dl)
endif()

if(DEFINED TINYASR_STATIC_LIBRARY)
    set(MT_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/llama-runtime/.cache")
    if(NOT EXISTS "${MT_ROOT}/lib/libllama.a")
        message(FATAL_ERROR "Run native/llama-runtime/build-arm64.sh first")
    endif()
    add_library(mtllama SHARED translation.cpp)
    target_include_directories(mtllama PRIVATE "${MT_ROOT}/include")
    target_link_libraries(mtllama PRIVATE
        "${MT_ROOT}/lib/libllama.a"
        "${MT_ROOT}/lib/libggml.a"
        "${MT_ROOT}/lib/libggml-cpu.a"
        "${MT_ROOT}/lib/libggml-base.a"
        android log dl)
endif()
