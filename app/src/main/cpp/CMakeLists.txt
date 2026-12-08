cmake_minimum_required(VERSION 3.22.1)
project("gn_native_engine" LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(
        gn_native_engine
        SHARED
        gn_native_engine.cpp
)

find_library(
        log-lib
        log
)

target_link_libraries(
        gn_native_engine
        ${log-lib}
)
