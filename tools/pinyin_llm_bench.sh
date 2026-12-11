#!/data/data/com.termux/files/usr/bin/bash
# 段落整理大模型（本机 MNN）修拼音串的性能与质量基准。用法: ./tools/pinyin_llm_bench.sh PORT [REPS]
PORT=${1:-44805}
run(){
  local raw="$1" want="$2"
  local t0=$(date +%s%N)
  local out=$(curl -s -m 120 "http://127.0.0.1:$PORT/api/llm/test" -d "{\"prompt\":\"这是打错的拼音串，修理成正确拼音（小写、无空格、无标点）。错误串：$raw\"}")
  local t1=$(date +%s%N)
  local ms=$(( (t1-t0)/1000000 ))
  local reply=$(printf '%s' "$out" | python3 -c 'import json,sys
try: print(json.load(sys.stdin).get("reply","").strip()[:80])
except Exception: print("<err>")')
  echo "$raw -> want:[$want] got:[$reply] wall:${ms}ms"
}
run "nihoa" "nihao"
run "niihao" "nihao"
run "niho" "nihao"
run "vhang" "chang"
run "vhangniang" "changjiang"
run "jinntian tianqi bucuo" "jintian tianqi bucuo"
run "haoma" "haoma"
run "xiezai" "xie zai"
run "woqugongyuanma" "wo qu gongyuan ma"
run "chajua wanle" "chagua wanle"
