cmake_minimum_required(VERSION 3.10.2)

project(nativeplayer)

set(CMAKE_BUILD_TYPE Debug)
add_library(
        nativeplayer
        SHARED
        nativeplayer.cpp
)

find_library(
    log-lib
    log
)

find_library(
        android-lib
        android
)

find_library(mediandk-lib mediandk)
find_library(GLESv2-lib GLESv2)
find_library(EGL-lib EGL)
find_library(opensles-lib OpenSLES)

# 预留 ffmpeg so 路径，后续可添加

set(FFMPEG_HEADER_DIR ${CMAKE_SOURCE_DIR}/ffmpeg/${ANDROID_ABI})
set(FFMPEG_LIB_DIR ${CMAKE_SOURCE_DIR}/../jniLibs/${ANDROID_ABI})

include_directories(${FFMPEG_HEADER_DIR}/include)

add_library(avfilter
            SHARED
            IMPORTED)
set_target_properties(avfilter
        PROPERTIES IMPORTED_LOCATION
        ${FFMPEG_LIB_DIR}/libavfilter.so)

add_library(avformat
        SHARED
        IMPORTED)
set_target_properties(avformat
        PROPERTIES IMPORTED_LOCATION
        ${FFMPEG_LIB_DIR}/libavformat.so)

add_library(avutil
        SHARED
        IMPORTED)
set_target_properties(avutil
        PROPERTIES IMPORTED_LOCATION
        ${FFMPEG_LIB_DIR}/libavutil.so)

add_library(swresample
        SHARED
        IMPORTED)
set_target_properties(swresample
        PROPERTIES IMPORTED_LOCATION
        ${FFMPEG_LIB_DIR}/libswresample.so)

add_library(swscale
        SHARED
        IMPORTED)
set_target_properties(swscale
        PROPERTIES IMPORTED_LOCATION
        ${FFMPEG_LIB_DIR}/libswscale.so)

add_library(avdevice
        SHARED
        IMPORTED)
set_target_properties(avdevice
        PROPERTIES IMPORTED_LOCATION
        ${FFMPEG_LIB_DIR}/libavdevice.so)

add_library(avcodec
        SHARED
        IMPORTED)
set_target_properties(avcodec
        PROPERTIES IMPORTED_LOCATION
        ${FFMPEG_LIB_DIR}/libavcodec.so)

# 指定编译目标库时，cmake要链接的库
target_link_libraries(
#    ffmpegplayer
    nativeplayer
    ${log-lib}
    ${android-lib}
    ${mediandk-lib}
    ${GLESv2-lib}
    ${EGL-lib}
    ${opensles-lib}
    avfilter
    avformat
    avutil
    swresample
    swscale
    avdevice
    avcodec
) 