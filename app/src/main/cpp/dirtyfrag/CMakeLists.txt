cmake_minimum_required(VERSION 3.22)
project(dfroot)
enable_language(ASM)

set(JNI_DIR ${CMAKE_CURRENT_SOURCE_DIR})

set(CMAKE_ASM_FLAGS "${CMAKE_ASM_FLAGS} -I${JNI_DIR}")
set(CMAKE_C_FLAGS   "${CMAKE_C_FLAGS} ${C_FLAGS} -I${JNI_DIR} -Wall -Wextra -fno-stack-protector -fomit-frame-pointer")

if(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(SPLICEHELPER "${JNI_DIR}/splicehelper32")
    set(SPLICE_SOURCE "${JNI_DIR}/splicehelper32.c")
    set(SHELLCODE_SOURCE "${JNI_DIR}/libcxx_arm32.S")
    set(ELF_PARSER_SOURCE "${JNI_DIR}/elf_parser32.c")
    set(DFROOT_DEFINITIONS DFROOT_ARM32=1)
else()
    set(SPLICEHELPER "${JNI_DIR}/splicehelper")
    set(SPLICE_SOURCE "${JNI_DIR}/splicehelper.c")
    set(SHELLCODE_SOURCE "${JNI_DIR}/libcxx.S")
    set(ELF_PARSER_SOURCE "${JNI_DIR}/elf_parser.c")
    set(DFROOT_DEFINITIONS)
endif()

add_custom_command(
    OUTPUT "${SPLICEHELPER}"
    COMMAND "${CMAKE_C_COMPILER}"
            --target=${CMAKE_C_COMPILER_TARGET}
            --sysroot=${CMAKE_SYSROOT}
            "${SPLICE_SOURCE}"
            -o "${SPLICEHELPER}"
            -nodefaultlibs -nostartfiles -ffreestanding -static
    COMMAND "${CMAKE_STRIP}" "${SPLICEHELPER}"
    DEPENDS "${SPLICE_SOURCE}"
    COMMENT "Building splicehelper"
)
add_custom_target(splicehelper_bin DEPENDS "${SPLICEHELPER}")

set(KO_FILES
    "${JNI_DIR}/ko/dfroot-android12-5.10.ko"
    "${JNI_DIR}/ko/dfroot-android13-5.10.ko"
    "${JNI_DIR}/ko/dfroot-android13-5.15.ko"
    "${JNI_DIR}/ko/dfroot-android14-5.15.ko"
    "${JNI_DIR}/ko/dfroot-android14-6.1.ko"
    "${JNI_DIR}/ko/dfroot-android15-6.6.ko"
    "${JNI_DIR}/ko/dfroot-android16-6.12.ko"
    "${JNI_DIR}/ko/dfroot-android17-6.18.ko"
)

# AGP packages one helper under each ABI directory. The app selects the helper
# and linker that match the device's userspace at runtime.
add_executable(dfroot exp.c "${SHELLCODE_SOURCE}" "${ELF_PARSER_SOURCE}")
add_dependencies(dfroot splicehelper_bin)
target_compile_definitions(dfroot PRIVATE ${DFROOT_DEFINITIONS})
set_target_properties(dfroot PROPERTIES
    PREFIX "lib"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")

set_source_files_properties(exp.c PROPERTIES
    OBJECT_DEPENDS "${KO_FILES};${SPLICEHELPER}")

target_link_libraries(dfroot log)
target_link_options(dfroot PRIVATE -Wl,-z,max-page-size=16384)

add_executable(bootstrap bootstrap.c)
set_target_properties(bootstrap PROPERTIES
    PREFIX "lib"
    SUFFIX ".so"
    RUNTIME_OUTPUT_DIRECTORY "${CMAKE_LIBRARY_OUTPUT_DIRECTORY}")
target_link_options(bootstrap PRIVATE -Wl,-z,max-page-size=16384)

