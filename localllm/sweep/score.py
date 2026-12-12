"""Deterministic scoring for the two local-LLM features.

Everything here is pure text so a sweep can be re-scored without re-running the engine. The
polish half is a faithful port of PolishGuard (same patterns, same bounds), so "guard" in the
report means exactly what the app would accept, not an approximation.
"""
import json
import re

HAN = re.compile(r"[\u4e00-\u9fff]")
NUM = re.compile(r"\d+(?:\.\d+)?")
FENCE = re.compile(r"(?s)```(?:json)?\s*(.*?)```")
PUNCT = "，。！？；：、,.!?;:"


def han_only(text):
    return "".join(HAN.findall(text or ""))


def bigrams(text):
    han = han_only(text)
    return {han[i:i + 2] for i in range(len(han) - 1)}


def ratio(part, whole):
    return len(part) / len(whole) if whole else 0.0


def numbers(text):
    return set(NUM.findall(text or ""))


def first_json_object(text):
    """Same rule as go/llm.go extractJSON: drop a fence, then take the first balanced {...}."""
    text = (text or "").strip()
    m = FENCE.search(text)
    if m:
        text = m.group(1).strip()
    start = text.find("{")
    if start < 0:
        return ""
    depth, in_string, escape = 0, False, False
    for index in range(start, len(text)):
        ch = text[index]
        if escape:
            escape = False
        elif ch == "\\" and in_string:
            escape = True
        elif ch == '"':
            in_string = not in_string
        elif in_string:
            continue
        elif ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return text[start:index + 1]
    return ""


# ---------------------------------------------------------------------------
# 重点内容提取
# ---------------------------------------------------------------------------

def _todo_texts(obj):
    out = []
    for item in obj.get("todos") or []:
        if isinstance(item, dict):
            out.append((str(item.get("text") or ""), item.get("due"), item.get("priority")))
        else:
            out.append((str(item), None, None))
    return out


def _facts(obj):
    out = []
    for item in obj.get("facts") or []:
        if isinstance(item, dict):
            out.append((str(item.get("q") or ""), str(item.get("a") or "")))
        else:
            out.append(("", str(item)))
    return out


def score_extract(gold, reply, input_text):
    obj = None
    raw = first_json_object(reply)
    error = ""
    if not raw:
        error = "no-json"
    else:
        try:
            obj = json.loads(raw)
        except Exception as exc:  # noqa: BLE001 - the message is the metric
            error = "json:" + str(exc)[:60]
    if not isinstance(obj, dict):
        return {"ok": False, "error": error or "not-object"}

    todos = _todo_texts(obj)
    facts = _facts(obj)
    title = str(obj.get("title") or "")
    content = str(obj.get("content") or "")
    flat = " ".join([title, content] + [f"{q}{a}" for q, a in facts] + [t[0] for t in todos])

    allowed = numbers(input_text) | set(gold.get("numbers") or [])
    for want in gold.get("todos") or []:
        allowed |= numbers(str(want.get("due") or "")) | numbers(str(want.get("time") or ""))
    novel = sorted(numbers(flat) - allowed)

    matched, date_ok, time_ok, missing = 0, 0, 0, []
    used = set()
    for want in gold.get("todos") or []:
        hit = None
        for index, (text, due, _) in enumerate(todos):
            if all(kw in text for kw in want["kw"]):
                hit = (index, text, due)
                break
        if hit is None:
            missing.append("+".join(want["kw"]))
            continue
        used.add(hit[0])
        matched += 1
        due = str(hit[2] or "")
        if want.get("due") and due.startswith(want["due"]):
            date_ok += 1
            if not want.get("time") or due.endswith("T" + want["time"]):
                time_ok += 1

    optional = [kw for want in gold.get("todos_optional") or [] for kw in [want["kw"]]]
    spurious = []
    for index, (text, _, _) in enumerate(todos):
        if index in used:
            continue
        if any(all(kw in text for kw in kws) for kws in optional):
            continue
        spurious.append(text[:24])

    facts_hit = 0
    for want in gold.get("facts") or []:
        for q, a in facts:
            q_ok = any(kw in q or q in kw for kw in want["q"])
            a_ok = any(kw in a for kw in want["a"])
            if q_ok and a_ok:
                facts_hit += 1
                break
    dup_q = len(facts) - len({q for q, _ in facts})

    input_numbers = {n for n in numbers(input_text) if len(n) >= 3}
    kept = len(input_numbers & numbers(flat))

    return {
        "ok": True,
        "error": "",
        "title_len": len(title),
        "content_len": len(content),
        "todos": len(todos),
        "todo_hit": matched,
        "todo_need": len(gold.get("todos") or []),
        "due_ok": date_ok,
        "due_need": sum(1 for t in gold.get("todos") or [] if t.get("due")),
        "time_ok": time_ok,
        "time_need": sum(1 for t in gold.get("todos") or [] if t.get("time")),
        "missing": missing,
        "spurious": spurious,
        "facts": len(facts),
        "facts_hit": facts_hit,
        "facts_need": len(gold.get("facts") or []),
        "dup_q": dup_q,
        "facts_shape": "obj" if facts and all(q for q, _ in facts) else ("str" if facts else "none"),
        "novel_numbers": novel,
        "num_kept": kept,
        "num_need": len(input_numbers),
        "tags": len(obj.get("tags") or []),
        "chatter": len(reply) - (reply.find(raw) + len(raw)),
        "pretty": raw.count("\n"),
        "todos_forbidden": bool(gold.get("todos_forbidden")) and len(todos) > 0,
    }


# ---------------------------------------------------------------------------
# 输入法润色：PolishGuard 的 Python 版
# ---------------------------------------------------------------------------

LEADING = re.compile(r"^\s*(?:嗯+|呃+|啊+|哦+|唉+|那个|这个|就是说|然后呢|然后|就是|所以说|所以|那)[，,、:：\s]*")
REPEATED = re.compile(r"(.)\1{2,}")
STUTTER = re.compile(r"(这个|那个|然后|就是|所以)\1+")
SPACES = re.compile(r"[ \t]{2,}")
TERMINAL = re.compile(r"[。！？!?；;：:，,、\.\s]+$")
THINK = re.compile(r"(?s) thinking.*?</think>|^(?:好的|润色后的?正文|输出)[:：\s]*")
REFUSALS = ("抱歉", "无法", "作为一个", "作为AI", "AI 助手", "我不能")
MARKUP = re.compile(r"(?m)^(?:#{1,6}|[-*+]|[0-9]+[.)]|>) ")

FILLERS = ("嗯", "呃", "那个", "就是说", "然后", "这个吧", "我我", "觉得觉得")


def guard_clean(text):
    if text is None:
        return ""
    value = THINK.sub("", (text or "").replace("<eop>", "")).strip()
    while True:
        nxt = LEADING.sub("", value, count=1)
        if nxt == value:
            break
        value = nxt.strip()
    return SPACES.sub(" ", value).strip()


def guard_collapse(text):
    return STUTTER.sub("$1", REPEATED.sub("$1", text or ""))


def guard_punctuate(text):
    value = (text or "").strip()
    if not value:
        return value
    question = any(value.endswith(s) for s in ("吗", "呢", "么", "吧")) or any(
        s in value for s in ("什么", "怎么", "为什么"))
    return TERMINAL.sub("", value) + ("？" if question else "。")


def _sentences(text):
    return max(1, sum(1 for ch in text or "" if ch in "。！？!?"))


def guard_acceptable(level, raw, polished):
    if not polished or not raw:
        return False
    value = polished.strip()
    if not value:
        return False
    if any(part in value for part in REFUSALS):
        return False
    if level != 3 and MARKUP.search(value):
        return False
    before, after = len(raw), len(value)
    if level == 3:
        if after < before * 0.3 or after > before * 2 + 40 or after > 2000:
            return False
        return abs(_sentences(raw) - _sentences(value)) <= 8
    if level == 2:
        if after < before * 0.6 or after > before * 1.35 + 6:
            return False
        return abs(_sentences(raw) - _sentences(value)) <= 2
    if after < max(2, before - max(6, before // 2)):
        return False
    if after > before + max(4, before // 10):
        return False
    return abs(_sentences(raw) - _sentences(value)) <= 1


def score_polish(level, source, gold, reply):
    cleaned = guard_punctuate(guard_collapse(guard_clean(reply)))
    accepted = guard_acceptable(level, source, cleaned)
    out_bigrams = bigrams(cleaned)
    gold_bigrams = bigrams(gold)
    known = bigrams(source) | gold_bigrams
    novel = out_bigrams - known
    filler = sum(cleaned.count(word) for word in FILLERS)
    return {
        "accepted": accepted,
        "content_recall": ratio(out_bigrams & gold_bigrams, gold_bigrams),
        "novel_ratio": ratio(novel, out_bigrams),
        "filler": filler,
        "filler_rate": 100.0 * filler / max(1, len(han_only(cleaned))),
        "punct": sum(1 for ch in cleaned if ch in PUNCT),
        "len_ratio": len(cleaned) / max(1, len(gold)),
        "verbatim": cleaned.strip() == source.strip(),
        "similarity": _similarity(cleaned, gold),
        "meta_talk": any(word in cleaned[:24] for word in ("规则", "提示词", "以下是", "改写后", "润色")),
        "empty": not cleaned.strip(),
        "text": cleaned,
    }


def _similarity(a, b):
    import difflib
    return difflib.SequenceMatcher(None, a, b).ratio()
