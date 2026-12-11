#!/usr/bin/env python3
"""prompt_matrix 的输出判定：和 go/llm.go 的 extractJSON 同一个口径，
取第一个配对的 {...}（剥掉围栏与尾随杂音），再 json.loads。
stdout 一行摘要：title / todos（带 due）/ tags / facts 数 / content 长度。
用法：llm-run 的全部 stdout 从 stdin 进来；name/user/stat 走参数。"""
import sys
import json

name, user, stat = sys.argv[1], sys.argv[2], sys.argv[3]
t = sys.stdin.read().strip()


def first_obj(s):
    i = s.find("{")
    if i < 0:
        return ""
    depth, instr, esc = 0, False, False
    for j in range(i, len(s)):
        c = s[j]
        if esc:
            esc = False
        elif c == "\\" and instr:
            esc = True
        elif c == '"':
            instr = not instr
        elif instr:
            pass
        elif c == "{":
            depth += 1
        elif c == "}":
            depth -= 1
            if depth == 0:
                return s[i:j + 1]
    return ""


t = first_obj(t)
try:
    o = json.loads(t)
except Exception as e:
    print(f"[{name}] {user}  JSON FAIL: {str(e)[:70]}")
    raise SystemExit

shape = []
for td in o.get("todos") or []:
    if isinstance(td, dict):
        shape.append((str(td.get("text", ""))[:28], td.get("due")))
    else:
        shape.append((str(td)[:32], None))
print(f"[{name}] {user}  {stat}")
print(f"    title={o.get('title')}")
print(f"    todos={json.dumps(shape, ensure_ascii=False)}")
print(f"    tags={o.get('tags')}  facts={len(o.get('facts') or [])}"
      f"  content={len(o.get('content') or '')}字")
