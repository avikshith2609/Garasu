cmake_minimum_required(VERSION 3.18)
project(garasu-upscale)

# Garasu: page upscaling with Real-ESRGAN's anime video model (realesr-animevideov3, 2x) on ncnn's Vulkan
# backend. The CI downloads the ncnn Android Vulkan SDK into third_party/ (see app/build.gradle.kts).

set(CMAKE_CXX_STANDARD 17)

set(NCNN_SDK_DIR "${NCNN_SDK_DIR}" CACHE PATH "Path to the ncnn Android Vulkan SDK")
if(NOT NCNN_SDK_DIR)
    message(FATAL_ERROR "NCNN_SDK_DIR is not set")
endif()

set(ncnn_DIR ${NCNN_SDK_DIR}/${ANDROID_ABI}/lib/cmake/ncnn)
find_package(ncnn REQUIRED)

add_library(garasu-upscale SHARED upscale_jni.cpp)
target_link_libraries(garasu-upscale ncnn android log jnigraphics)
