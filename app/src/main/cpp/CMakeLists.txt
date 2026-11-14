cmake_minimum_required(VERSION 3.22.1)
project(whisperbook_bridge)
add_library(whisperbook_bridge SHARED bridge.cpp)
target_link_libraries(whisperbook_bridge android log dl)

target_link_options(whisperbook_bridge PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
