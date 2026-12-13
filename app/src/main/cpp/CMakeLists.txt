cmake_minimum_required(VERSION 3.22.1)
project(beichen_astro_jni LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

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
