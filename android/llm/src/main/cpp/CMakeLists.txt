# libluna_llm.so (A8, SPEC-ANDROID.md 2.4): our JNI shim plus llama.cpp b8855 and ggml linked statically.
# LUNA_LLAMA_SRC is the copy made by :llm:syncLlamaSource (build/llama-src); the original checkout is
# never referenced here, so nothing CMake or ninja does can write into it.
cmake_minimum_required(VERSION 3.22.1)
project(luna_llm C CXX)

if(NOT DEFINED LUNA_LLAMA_SRC OR NOT EXISTS "${LUNA_LLAMA_SRC}/include/llama.h")
    message(FATAL_ERROR "LUNA_LLAMA_SRC must point at the copied llama.cpp tree (run :llm:syncLlamaSource)")
endif()

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
# Static archives that end up inside a shared library must be position independent.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# llama.cpp + ggml as static libraries (options come from llm/build.gradle.kts).
add_subdirectory("${LUNA_LLAMA_SRC}" llama-build EXCLUDE_FROM_ALL)

add_library(luna_llm SHARED luna_llm.cpp)
target_compile_options(luna_llm PRIVATE -Wall -Wextra -fvisibility=hidden)
target_link_libraries(luna_llm PRIVATE llama ggml android log)
target_link_options(luna_llm PRIVATE
    # 16 KB pages (Android 15+). NDK 27 with ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES already does this;
    # the explicit flag keeps it true if that default changes. Checked with llvm-readelf -l.
    "-Wl,-z,max-page-size=16384"
    # Drop unreferenced llama/ggml code and keep only JNI_OnLoad/Java_* exported.
    "-Wl,--gc-sections"
    "-Wl,--exclude-libs,ALL"
)
