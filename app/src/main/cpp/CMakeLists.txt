cmake_minimum_required(VERSION 3.22.1)
project(tdjson_jni C)

# Prebuilt TDLib (built by /tmp/td/example/android/build-tdlib.sh) is copied here:
#   app/src/main/jniLibs/<abi>/libtdjson.so
# The JNI shim only links against the C API at runtime through dlopen-free static linking
# to the shared library, so we declare the import library path explicitly.
add_library(tdjson SHARED IMPORTED)
set_target_properties(tdjson PROPERTIES
    IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/libtdjson.so")

add_library(tdjson_jni SHARED tdjson_jni.c)
target_include_directories(tdjson_jni PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/td")
target_link_libraries(tdjson_jni tdjson log)
