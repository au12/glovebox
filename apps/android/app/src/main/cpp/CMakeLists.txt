# CANary's engine (copied in by tools/sync-canary.sh) and the glue that runs it on the phone.
cmake_minimum_required(VERSION 3.22)
project(canary C)

file(READ "${CMAKE_CURRENT_LIST_DIR}/canary_core/VERSION" CANARY_VERSION)
string(STRIP "${CANARY_VERSION}" CANARY_VERSION)

file(GLOB CORE_SOURCES CONFIGURE_DEPENDS "${CMAKE_CURRENT_LIST_DIR}/canary_core/src/*.c")
add_library(canary SHARED canary_jni.c phone_engine.c ${CORE_SOURCES} cJSON/cJSON.c)
target_include_directories(canary PRIVATE canary_core/include cJSON)
target_compile_definitions(canary PRIVATE CN_FW_VERSION="${CANARY_VERSION}-app")
target_compile_options(canary PRIVATE -std=gnu11 -Wall -Wno-unused-parameter -O2)
target_link_libraries(canary log)
