cmake_minimum_required(VERSION 3.22.1)
project(beichen_astro_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 本工程仍使用 NDK r25。让自己编译的 ARM64 相机桥同时支持 4 KB 和 16 KB 内存页。
if(ANDROID_ABI STREQUAL "arm64-v8a")
    add_link_options("-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
endif()

set(TOUPCAM_LIB "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libtoupcam.so")

if(EXISTS "${TOUPCAM_LIB}")
    add_library(toupcam_prebuilt SHARED IMPORTED)
    set_target_properties(toupcam_prebuilt PROPERTIES
        IMPORTED_LOCATION "${TOUPCAM_LIB}"
    )

    add_library(toupcam_guide SHARED
        toupcam_guide_jni.cpp
    )

    target_include_directories(toupcam_guide PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}"
    )

    target_link_libraries(toupcam_guide PRIVATE
        toupcam_prebuilt
        log
    )
else()
    message(STATUS "libtoupcam.so not present for ABI ${ANDROID_ABI}; skipping toupcam_guide")
endif()


# FReLIT Nikon D5100 (FReLIT-D5100-Main v1.3.0) native transport + embedded FR80 RAM payload.
# Required Notice: Copyright (c) 2026 Narrowcat (https://github.com/Narrowcat/FReLIT-CMOS)
add_library(frelit_d5100 SHARED
    frelit/d5100_ptp_usb_gen.cpp
    frelit/frelit_jni.cpp
    frelit/frelit_pixels.cpp
)
target_include_directories(frelit_d5100 PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/frelit")
target_compile_options(frelit_d5100 PRIVATE -O2 -fvisibility=hidden -Wall -Wno-unused-function)
target_link_libraries(frelit_d5100 PRIVATE log z)
