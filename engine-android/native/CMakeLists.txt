cmake_minimum_required(VERSION 3.22.1)
project(terraria_mono_host C)

if(NOT ANDROID)
    message(FATAL_ERROR "Build this JNI library with the Android NDK, not a host compiler")
endif()
if(NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "Only arm64-v8a is supported by this experiment")
endif()

# Deliberately a diagnostic-only stub. Do not link the unsupported standalone
# .NET Android Mono runtime pack into the app or invoke its embedding APIs.
add_library(terraria_mono_host SHARED mono_server_host.c)
target_compile_features(terraria_mono_host PRIVATE c_std_11)
target_compile_options(terraria_mono_host PRIVATE -Wall -Wextra -Wformat=2 -Werror)
target_link_libraries(terraria_mono_host PRIVATE log)
