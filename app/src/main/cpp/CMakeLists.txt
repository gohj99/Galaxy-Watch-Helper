cmake_minimum_required(VERSION 3.22)
project(galaxy_watch_helper_native)

# Build the payload for both Android ARM ABIs. DirtyFrag uses the matching
# userspace payload at runtime, so a 32-bit userspace gets the ARM32 helper and
# bootstrap while a 64-bit userspace gets the ARM64 pair.
if(ANDROID_ABI STREQUAL "arm64-v8a" OR ANDROID_ABI STREQUAL "armeabi-v7a")
    add_subdirectory(dirtyfrag)
endif()
