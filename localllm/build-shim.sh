#!/bin/sh
# Build the local-model shim (localllm/enote_llm.cpp) into localllm/out/arm64-v8a/libenote_llm.so
# and make sure the pinned MNN runtime sits next to it.
#
# The APK ships libenote_llm.so (our ~30 KB C shim) plus the pinned MNN 3.6.2 prebuilts
# (libllm / libMNN / libMNN_Express / the backend stubs libllm declares / libc++_shared).
# The prebuilts live in jniLibs/arm64-v8a/ so the app packs them the usual way; this script
# only rebuilds the shim, and refreshes the prebuilts when they are missing.
#
# Run by ./build.sh. Manual run: sh localllm/build-shim.sh   (never "sh" needs bash)
set -eu
cd "$(dirname "$0")/.."
ABI=arm64-v8a
OUT="localllm/out/$ABI"
DEPS="localllm/deps"
JNI="jniLibs/$ABI"

SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/android-sdk}}
NDK=${NDK:-$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1)}
if [ -z "${NDK:-}" ] || [ ! -d "$NDK" ]; then
  echo "localllm: 没有 NDK（$SDK/ndk），跳过本地模型引擎" >&2
  exit 0
fi
if [ -x "$NDK/toolchains/llvm/prebuilt/linux-arm64/bin/aarch64-linux-android26-clang++" ]; then
  HOST=linux-arm64
elif [ -x "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang++" ]; then
  HOST=linux-x86_64
else
  echo "localllm: NDK 里没有 aarch64 clang++（$NDK），跳过" >&2
  exit 0
fi
CXX="$NDK/toolchains/llvm/prebuilt/$HOST/bin/aarch64-linux-android26-clang++"

python3 localllm/mnn-deps.py "$DEPS" || exit 0

mkdir -p "$OUT" "$JNI"
"$CXX" -x c++ -std=c++17 -O2 -fPIC -shared -fvisibility=hidden \
  -I "$DEPS/include" -I "$DEPS/include/llm" \
  -o "$OUT/libenote_llm.so" localllm/enote_llm.cpp \
  -L "$DEPS/lib/arm64-v8a" -lllm -lMNN -lMNN_Express -llog \
  || { echo "localllm: shim 编译失败" >&2; exit 1; }

# Third-party runtime: copy once (and refresh a truncated/旧 copy). Never rebuilt here.
for so in "$DEPS"/lib/arm64-v8a/*.so; do
  name=$(basename "$so")
  [ -f "$JNI/$name" ] && [ "$(stat -c%s "$JNI/$name")" = "$(stat -c%s "$so")" ] && continue
  cp "$so" "$JNI/$name"
  echo "localllm: 复制 $name"
done

echo "localllm: $OUT/libenote_llm.so ($(stat -c%s "$OUT/libenote_llm.so") bytes)"
