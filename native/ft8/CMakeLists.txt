cmake_minimum_required(VERSION 3.18.1)

project(ft8core C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

set(FT8LIB_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/ft8_lib)
set(GLUE_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/ft8af_glue)

add_library(ft8core SHARED
    ${FT8LIB_ROOT}/ft8/encode.c
    ${FT8LIB_ROOT}/ft8/decode.c
    ${FT8LIB_ROOT}/ft8/ldpc.c
    ${FT8LIB_ROOT}/ft8/osd.c
    ${FT8LIB_ROOT}/ft8/crc.c
    ${FT8LIB_ROOT}/ft8/message.c
    ${FT8LIB_ROOT}/ft8/pack.c
    ${FT8LIB_ROOT}/ft8/unpack.c
    ${FT8LIB_ROOT}/ft8/text.c
    ${FT8LIB_ROOT}/ft8/constants.c
    ${FT8LIB_ROOT}/common/monitor.c
    ${FT8LIB_ROOT}/fft/kiss_fft.c
    ${FT8LIB_ROOT}/fft/kiss_fftr.c
    ${GLUE_ROOT}/gfsk.c
    ${GLUE_ROOT}/fft_display.c
    ${GLUE_ROOT}/ft8_subtract.c
    ${GLUE_ROOT}/ft8_fine.c
    ${GLUE_ROOT}/ft8_xslot.c
    ${CMAKE_CURRENT_SOURCE_DIR}/src/ft8_core.c
    ${CMAKE_CURRENT_SOURCE_DIR}/src/ft8_resample.c
    ${CMAKE_CURRENT_SOURCE_DIR}/src/ft8_jni.c
)

target_include_directories(ft8core PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
    ${FT8LIB_ROOT}
    ${GLUE_ROOT}
)

target_compile_definitions(ft8core PRIVATE _GNU_SOURCE)

target_compile_options(ft8core PRIVATE
    -O2
    -Wno-unused-function
    -Wno-deprecated-non-prototype
)

if(ANDROID)
    target_link_options(ft8core PRIVATE "-Wl,-z,max-page-size=16384")
endif()

find_library(M_LIB m)
if(M_LIB)
    target_link_libraries(ft8core ${M_LIB})
endif()
