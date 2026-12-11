#!/data/data/com.termux/files/usr/bin/bash
# 第二轮：few-shot 把输出压回小写拼音串。用法: ./tools/pinyin_llm_bench.sh PORT [fewshot]
PORT=${1:-44805}
FS='把错误拼音修成正确拼音，只输出小写拼音串。例：niho→nihao vhang→chang nihoa→nihao buhaiyisi→buhaoyisi。'
run(){
  local raw="$1" want="$2"
  local t0=$(date +%s%N)
  local out=$(curl -s -m 120 "http://127.0.0.1:$PORT/api/llm/test" -d "{\"prompt\":\"$FS 错误串：$raw\"}")
  local t1=$(date +%s%N)
  local ms=$(( (t1-t0)/1000000 ))
  local reply=$(printf '%s' "$out" | python3 -c 'import json,sys
try: print(json.load(sys.stdin).get("reply","").strip()[:80])
except Exception: print("<err>")')
  echo "$raw -> want:[$want] got:[$reply] wall:${ms}ms"
}
run "nihoa" "nihao"
run "vhang" "chang"
run "vhangniang" "changjiang"
run "chajua wanle" "chagua wanle"
run "woqugongyuanma" "woqugongyuanma"
