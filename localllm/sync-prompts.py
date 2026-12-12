#!/usr/bin/env python3
"""把 go/llm.go 里的 systemPromptTemplate 抽成 localllm/prompts/system.txt。

为什么要抽：Termux 里的 bench 用**同一段提示词**跑同一个模型，才能回答「本机解析出来的
JSON 到底可不可用」。手抄一份必然漂移 —— 改了提示词却还在用上周那份 bench，量出来的
质量就不是这个 app 的了。

{{NOW}} / {{WEEK}} 固定成某个时间：bench 要可重复，不能每跑一次事实抽取的答案就变。

usage: sync-prompts.py [now] [week]
"""
import pathlib
import re
import sys

root = pathlib.Path(__file__).resolve().parent.parent
src = root / "go" / "llm.go"
m = re.search(r"const systemPromptTemplate = `(.*?)`", src.read_text(encoding="utf-8"), re.S)
if not m:
    raise SystemExit("go/llm.go 里找不到 systemPromptTemplate")
now = sys.argv[1] if len(sys.argv) > 1 else "2026-12-06 19:30"
week = sys.argv[2] if len(sys.argv) > 2 else "六"
import datetime

anchor_at = datetime.datetime.strptime(now, "%Y-%m-%d %H:%M")
monday = anchor_at - datetime.timedelta(days=anchor_at.weekday())
fmt = lambda value: value.strftime("%Y-%m-%d")  # noqa: E731
next_friday = monday + datetime.timedelta(days=4)
if next_friday.date() < anchor_at.date():
    next_friday += datetime.timedelta(days=7)
anchor = (
    "明天=" + fmt(anchor_at + datetime.timedelta(days=1))
    + "；后天=" + fmt(anchor_at + datetime.timedelta(days=2))
    + "；下周一=" + fmt(monday + datetime.timedelta(days=7))
    + "；本周五=" + fmt(next_friday)
    + "；下周三=" + fmt(monday + datetime.timedelta(days=9))
    + "；下周五=" + fmt(monday + datetime.timedelta(days=11))
    + "；下周末=" + fmt(monday + datetime.timedelta(days=12)) + "。\n"
    "   「X天后 / X周后」= 今天加 X（三个月后≈" + fmt(anchor_at + datetime.timedelta(days=90)) + "）；"
    "晚上8点=当天T20:00，半小时后=当前时间+30分钟。\n"
    "   某个星期几已经过去时，取下一个同名星期几。"
)
out = root / "localllm" / "prompts" / "system.txt"
out.parent.mkdir(parents=True, exist_ok=True)
out.write_text(m.group(1).replace("{{NOW}}", now).replace("{{WEEK}}", week).replace("{{ANCHOR}}", anchor),
               encoding="utf-8")
print("wrote", out, len(out.read_text(encoding="utf-8")), "chars")
