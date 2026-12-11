#!/bin/sh
# 把一个 HF 仓库里的 MNN 导出拉到 Download/<名字>/，给本机模型换引擎用。
#
#   tools/hf_pull_model.sh taobao-mnn/Qwen3.5-2B-MNN [仓库内子目录…]
#
# 只拉 llm 那几件（config.json / llm.mnn / llm.mnn.weight / llm_config.json /
# tokenizer.*）：visual.mnn、audio.mnn 这些多模态附件 eNote 用不到，几百 MB 白下。
# 已经在的、大小对得上的文件跳过（HF 的 resolve 链接跟着 commit 走，重跑很便宜）。
set -eu
REPO=${1:?usage: hf_pull_model.sh <owner/repo> [files…]}
shift
D="$HOME/storage/shared/Download/$(basename "$REPO")"
mkdir -p "$D"
FILES=${*:-"config.json llm.mnn llm.mnn.weight llm_config.json tokenizer.mtok tokenizer.txt refresh_metadata.json"}
for f in $FILES; do
  case "$f" in *.json|*tokenizer*|*metadata*) want="" ;; *) want="" ;; esac
  url="https://huggingface.co/$REPO/resolve/main/$f"
  # 先用 HEAD 拿远端大小；404 就跳过（不同仓库的文件组合不一样）。
  code=$(curl -sIL -o /dev/null -w '%{http_code}' --max-time 60 "$url" || echo 000)
  [ "$code" = 200 ] || { echo "skip $f (HTTP $code)"; continue; }
  size=$(curl -sIL -w '%{size_download}\n' -o /dev/null --max-time 60 "$url" >/dev/null; curl -sLI --max-time 60 "$url" | tr -d '\r' | awk 'tolower($1)=="content-length:"{print $2}' | tail -1)
  if [ -f "$D/$f" ] && [ -n "$size" ] && [ "$(stat -c%s "$D/$f")" = "$size" ]; then
    echo "have $f ($(stat -c%s "$D/$f") bytes)"; continue
  fi
  echo "get  $f ($size bytes)"
  curl -sL --max-time 1800 -o "$D/$f.part" "$url" && mv "$D/$f.part" "$D/$f"
done
echo "==> $D"
ls -l "$D" | awk '{printf "    %-24s %10.1f MB\n", $9, $5/1048576}'
