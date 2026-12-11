#!/bin/sh
# 换本机模型时的横向评测：同一个提示词跑几个候选，量 tok/s、峰值内存、以及
# 「输出到底是不是能解析的 JSON」。
#
#   sh tools/model_matrix.sh                      跑 localllm/work/ 下所有已备好的模型
#   sh tools/model_matrix.sh Qwen3.5-2B-MNN       只跑指定的（按目录名匹配）
#   MAXTOK=512 M=4 sh tools/model_matrix.sh
#
# 为什么要量 JSON：这台机器上的活儿是把分享进来的东西整理成一条 JSON 笔记，
# 0.3B 那档「话说的挺像」但经常吐出解析不了的 JSON——只看流畅度会选错模型。
#
# 引擎与 app 一致（NDK clang 编的 llm-run-ndk + localllm/deps 里的 MNN 3.6.2）；
# libcxx_shared.so 必须 preload，否则 libllm 找不到 fstream 的 vtable。
set -eu
cd "$(dirname "$0")/../localllm"
M=${M:-4}
MAXTOK=${MAXTOK:-640}
FILTER=${1:-}
J=$PWD/../jniLibs/arm64-v8a

[ -x bench/llm-run-ndk ] || {
  NDK=${NDK:-$(ls -d "$HOME"/android-sdk/ndk/* | sort -V | tail -1)}
  "$NDK/toolchains/llvm/prebuilt/linux-arm64/bin/aarch64-linux-android26-clang++" \
    -x c++ -std=c++17 -O2 -I deps/include -I deps/include/llm \
    -o bench/llm-run-ndk llm-run.cpp -L deps/lib/arm64-v8a \
    -lllm -lMNN -lMNN_Express -llog -Wl,-rpath,"$PWD/deps/lib/arm64-v8a"
}

python3 sync-prompts.py >/dev/null

for src in "$HOME/storage/shared/Download"/*/; do
  name=$(basename "$src")
  [ -f "$src/config.json" ] || continue
  [ -f "$src/llm.mnn.weight" ] || continue
  case "$name" in *$FILTER*) ;; *) continue ;; esac
  work="work/matrix-$name"
  [ -d "$work" ] || python3 prep_model.py "$src" "$work" >/dev/null
  for u in prompts/user1.txt prompts/user2.txt prompts/user3.txt; do
    out=$(LD_PRELOAD="$J/libcxx_shared.so" LD_LIBRARY_PATH="$J:$PWD/deps/lib/arm64-v8a" \
      ./bench/llm-run-ndk "$work" prompts/system.txt "$u" "$MAXTOK" "$M" 2>/dev/null || true)
    stat_line=$(printf '%s\n' "$out" | grep '^{' | head -1)
    body=$(printf '%s\n' "$out" | sed -n '/^{/,$p' | tail -n +2)
    verdict=$(printf '%s' "$body" | python3 -c '
import sys, json
t = sys.stdin.read().strip()
t = t.replace("```json", "").replace("```", "").strip()
try:
    o = json.loads(t)
    keys = sorted(o.keys()) if isinstance(o, dict) else []
    print("JSON ok keys=" + ",".join(keys))
except Exception as e:
    print("JSON FAIL " + str(e)[:60])
')
    echo "== $name  $u"
    echo "   $stat_line"
    echo "   $verdict"
  done
done
