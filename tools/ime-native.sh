#!/usr/bin/env bash
# 输入法子模块的两个原生壳：sime（拼音引擎 JNI）与 polish（MNN 润色引擎 JNI）。
# 产物进 jniLibs/arm64-v8a/，随 build.sh 打包。NDK 缺失时跳过（vendored .so 已在树里）。
set -euo pipefail
cd "$(dirname "$0")/.."
NDK=${NDK:-$(ls -d "$HOME"/android-sdk/ndk/* 2>/dev/null | sort -V | tail -1)}
[ -n "${NDK:-}" ] || { echo "ime-native: no NDK under ~/android-sdk/ndk; skip (vendored .so kept)"; exit 0; }
cxx=""
for host in linux-arm64 linux-x86_64; do
  [ -x "$NDK/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android28-clang++" ] && \
    cxx="$NDK/toolchains/llvm/prebuilt/$host/bin/aarch64-linux-android28-clang++" && break
done
[ -n "$cxx" ] || { echo "ime-native: no clang++ for arm64 in $NDK; skip" >&2; exit 0; }

# sime：纯 C++20 + POSIX，不依赖外部库（lazytype 原样保留，sime 源码在 build/deps/sime）。
"$cxx" -std=c++20 -O2 -fPIC -shared -fvisibility=hidden \
  -I build/deps/sime/include -I build/deps/sime/src \
  -o jniLibs/arm64-v8a/liblazytype_sime.so \
  jni/sime_jni.cc build/deps/sime/src/*.cc -llog

# polish：链接 MNN 3.6.2 LLM 引擎——头文件与 .so 都复用 localllm/（eNote 本机模型的
# 同一份 MNN），APK 里因此只有一份 MNN。
"$cxx" -x c++ -std=c++17 -O2 -fPIC -shared -fvisibility=hidden \
  -I localllm/deps/include -I localllm/deps/include/llm \
  -o jniLibs/arm64-v8a/liblazytype_polish.so jni/polish/polish_jni.cpp.in \
  -L jniLibs/arm64-v8a -lllm -lMNN -lMNN_Express -llog

echo "ime-native: built liblazytype_sime.so + liblazytype_polish.so"
