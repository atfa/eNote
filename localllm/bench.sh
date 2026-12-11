#!/bin/sh
# 在 Termux 里用与 App 完全相同的引擎/模型跑一遍本机解析，回答「值不值得装进 app」。
#
# 它做四件事：取 MNN 3.6.2 依赖 → 编 llm-run（Termux 里的 clang++，不是 NDK）→ 从
# Download 里准备一个改了 is_visual 的运行副本（权重用符号链接，不复制）→ 跑提示词。
#
#   sh localllm/bench.sh                     每个已就住的模型各跑三条样例
#   sh localllm/bench.sh 2b                  只跑 2B
#   sh localllm/bench.sh pocket              只跑 Download/qwen-pocket
#   M=4 sh localllm/bench.sh 0.8b            换线程数
#
# 模型目录不在就跳过：一台手机不会同时存着三份导出。
#
# 注意：这是开发/度量工具，不进 APK；app 里走的是 localllm/enote_llm.cpp + go/localllm.go。
set -eu
cd "$(dirname "$0")"
D=deps
POOL=${POOL:-$HOME/lazytype/build/mnn-libs/jni/arm64-v8a}
M=${M:-4}
MAXTOK=${MAXTOK:-512}

[ -f "$D/lib/arm64-v8a/libllm.so" ] || python3 mnn-deps.py "$D"

mkdir -p bench
# -static-libstdc++ 不是可选项：Termux 的 clang 用 Termux 那份 libc++，而 MNN 预编译库
# 是按 NDK 的 libc++ 编的，两家的 basic_stringstream / basic_ifstream vtable 名字对不上，
# 动态链接会在 ld 阶段报 undefined symbol（enote_llm.cpp 里同一个坑，见它的 SinkBuf 注释）。
clang++ -x c++ -std=c++17 -O2 -I "$D/include" -I "$D/include/llm" \
  -o bench/llm-run llm-run.cpp \
  -L "$D/lib/arm64-v8a" -lllm -lMNN -lMNN_Express \
  -Wl,-rpath,"$PWD/$D/lib/arm64-v8a" || { echo "编译 llm-run 失败" >&2; exit 1; }

python3 sync-prompts.py

run() {  # run <模型目录> <名字>
  [ -d "$1" ] || { echo "########## $2  跳过：$1 不在本机上"; return 0; }
  python3 prep_model.py "$1" "work/$2-txt" >/dev/null
  for u in prompts/user1.txt prompts/user2.txt prompts/user3.txt; do
    echo "########## $2  $u"
    LD_LIBRARY_PATH="$D/lib/arm64-v8a:$POOL" ./bench/llm-run "work/$2-txt" prompts/system.txt "$u" "$MAXTOK" "$M"
  done
}

case ${1:-both} in
  pocket) run /sdcard/Download/qwen-pocket qwen-pocket ;;
  0.8b)   run /sdcard/Download/lazytype-polish qwen05b ;;
  2b)     run /sdcard/Download/lazytype-polish-2b qwen2b ;;
  *)      run /sdcard/Download/lazytype-polish-2b qwen2b
          run /sdcard/Download/lazytype-polish qwen05b
          run /sdcard/Download/qwen-pocket qwen-pocket ;;
esac
