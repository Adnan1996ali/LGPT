cmake_minimum_required(VERSION 3.22.1)
project("lgpt_native")

add_library(
    lgpt_native
    SHARED
    llama_bridge.cpp
)

# When linking llama.cpp locally, place it under app/src/main/cpp/llama.cpp and uncomment:
# add_subdirectory(llama.cpp)
# target_link_libraries(lgpt_native llama ggml log android)

find_library(log-lib log)
target_link_libraries(lgpt_native ${log-lib})
