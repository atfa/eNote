#!/bin/sh
# 提示词变体评测：同一个模型、同一批输入，换不同的系统提示词，看结构化输出差别。
#
#   sh tools/prompt_matrix.sh Qwen3.5-2B-MNN            跑 prompts/sys/*.txt 全部变体
#   sh tools/prompt_matrix.sh Qwen3.5-2B-MNN user4.txt  只跑指定输入
#
# 每个变体每个输入只打印 title / todos（带 due）/ tags 与 JSON 是否可解析——
# 提示词之争就是这几行的事，全文贴出来反而没人看。判定口径与 app 一致
# （tools/prompt_verdict.py = go 的 extractJSON + json.loads）。
set -eu
cd "$(dirname "$0")/../localllm"
MODEL=${1:?usage: prompt_matrix.sh <Download 里的模型目录名> [user prompt]}
INPUT=${2:-}
M=${M:-4}
MAXTOK=${MAXTOK:-640}
J=$PWD/../jniLibs/arm64-v8a
[ -x bench/llm-run-ndk ] || true

for sys in prompts/sys/*.txt; do
  v=$(basename "$sys" .txt)
  inputs=${INPUT:-user1.txt user2.txt user3.txt user4.txt}
  for u in $inputs; do
    [ -f "prompts/$u" ] || continue
    out=$(LD_PRELOAD="$J/libcxx_shared.so" LD_LIBRARY_PATH="$J:$PWD/deps/lib/arm64-v8a" \
      ./bench/llm-run-ndk "work/matrix-$MODEL" "$sys" "prompts/$u" "$MAXTOK" "$M" 2>/dev/null || true)
    stat=$(printf '%s\n' "$out" | grep '^{' | head -1 | sed 's/.*"genTokens":\([0-9]*\).*"tps":\([0-9.]*\).*/gen=\1 tps=\2/')
    # grep -v 剥掉 llm-run 的统计行（{"loadMs"…}）：不剥的话 verdict 会先把
    # 统计行当第一个 JSON 对象拿走，todos 永远显示 []。
    printf '%s\n' "$out" | grep -v '^{"loadMs"' | python3 ../tools/prompt_verdict.py "$v" "$u" "$stat"
  done
done
