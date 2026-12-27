cmake_minimum_required(VERSION 3.22.1)
project("vocal_engine" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(vocal_engine SHARED native_bridge.cpp)
target_include_directories(vocal_engine PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
# NEON-friendly FP32 throughput flags without breaking std::isfinite (-fno-fast-math semantics preserved)
target_compile_options(vocal_engine PRIVATE -O3 -fno-math-errno -fno-trapping-math -funroll-loops)

# Android 15+ (16 KB memory page size) ELF alignment compliance
target_link_options(vocal_engine PRIVATE "-Wl,-z,max-page-size=16384")

find_library(log-lib log)
target_link_libraries(vocal_engine ${log-lib})
