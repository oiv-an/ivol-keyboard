cmake_minimum_required(VERSION 3.22.1)
project(jni_latinime CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

file(GLOB_RECURSE LATINIME_CORE_SRC CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/*.cpp)

add_library(jni_latinime SHARED
        com_android_inputmethod_keyboard_ProximityInfo.cpp
        com_android_inputmethod_latin_BinaryDictionary.cpp
        com_android_inputmethod_latin_BinaryDictionaryUtils.cpp
        com_android_inputmethod_latin_DicTraverseSession.cpp
        jni_common.cpp
        ${LATINIME_CORE_SRC})

target_include_directories(jni_latinime PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src)
target_compile_options(jni_latinime PRIVATE
        -Wno-unused-parameter -Wno-unused-function -Wno-deprecated-declarations
        -Wno-unqualified-std-cast-call -Os)
target_link_libraries(jni_latinime log)
target_link_options(jni_latinime PRIVATE "-Wl,-z,max-page-size=16384")

# IVOL: llama.cpp for on-device Hy-MT2 translation (sources: tools/fetch-llama-cpp.sh).
set(LLAMA_DIR ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp)
if(NOT EXISTS ${LLAMA_DIR}/CMakeLists.txt)
    message(FATAL_ERROR "llama.cpp sources are missing, run ./tools/fetch-llama-cpp.sh")
endif()
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
# One CPU library per ARM feature level, the best one is chosen at run time.
set(GGML_BACKEND_DL ON CACHE BOOL "" FORCE)
set(GGML_CPU_ALL_VARIANTS ON CACHE BOOL "" FORCE)
add_subdirectory(${LLAMA_DIR} llama)

add_library(ivol_llm SHARED ivol_llm.cpp)
target_link_libraries(ivol_llm llama ggml log)
target_link_options(ivol_llm PRIVATE "-Wl,-z,max-page-size=16384")

# IVOL: second engine, only for the light 2-bit Hy-MT2 (llama.cpp PR #19357 + KleidiAI). It is a
# separate static build with hidden symbols, so it never mixes with the official llama.cpp above.
# Needs a CPU with dotprod, checked in IvolLlm.kt before the library is loaded.
include(ExternalProject)
set(LIGHT_SRC ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp-2bit)
if(NOT EXISTS ${LIGHT_SRC}/CMakeLists.txt)
    message(FATAL_ERROR "llama.cpp-2bit sources are missing, run ./tools/fetch-llama-cpp.sh")
endif()
set(LIGHT_BIN ${CMAKE_CURRENT_BINARY_DIR}/llama-light)
set(LIGHT_LIBS
        ${LIGHT_BIN}/src/libllama.a
        ${LIGHT_BIN}/ggml/src/libggml.a
        ${LIGHT_BIN}/ggml/src/libggml-cpu.a
        ${LIGHT_BIN}/ggml/src/libggml-base.a
        ${LIGHT_BIN}/_deps/kleidiai-build/libkleidiai.a)
ExternalProject_Add(llama_light
        SOURCE_DIR ${LIGHT_SRC}
        BINARY_DIR ${LIGHT_BIN}
        CMAKE_GENERATOR ${CMAKE_GENERATOR}
        CMAKE_ARGS
            -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
            -DANDROID_ABI=${ANDROID_ABI} -DANDROID_PLATFORM=${ANDROID_PLATFORM} -DANDROID_STL=c++_shared
            -DCMAKE_BUILD_TYPE=Release -DCMAKE_POSITION_INDEPENDENT_CODE=ON -DBUILD_SHARED_LIBS=OFF
            -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_CPU_KLEIDIAI=ON
            -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod
            -DLLAMA_BUILD_COMMON=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_TOOLS=OFF
            -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_OPENSSL=OFF
        BUILD_COMMAND ${CMAKE_COMMAND} --build <BINARY_DIR> --target llama
        INSTALL_COMMAND ""
        BUILD_BYPRODUCTS ${LIGHT_LIBS})

add_library(ivol_llm_light SHARED ivol_llm.cpp)
add_dependencies(ivol_llm_light llama_light)
target_compile_definitions(ivol_llm_light PRIVATE IVOL_LLM_LIGHT)
target_compile_options(ivol_llm_light PRIVATE -Wno-deprecated-declarations)
target_include_directories(ivol_llm_light PRIVATE ${LIGHT_SRC}/include ${LIGHT_SRC}/ggml/include)
target_link_libraries(ivol_llm_light -Wl,--start-group ${LIGHT_LIBS} -Wl,--end-group log dl m)
target_link_options(ivol_llm_light PRIVATE "-Wl,-z,max-page-size=16384"
        "-Wl,--version-script=${CMAKE_CURRENT_SOURCE_DIR}/ivol_llm_light.map")
