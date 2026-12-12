"""Prompt variants derived from the shipped text.

The shipped wording lives in go/llm.go (extraction) and PolishEngine.java (three polish
levels). Variants are edits applied to those strings, so a sweep never measures a stale copy:
if the shipped text changes shape, the replace() below raises instead of silently drifting.
"""
import os
import re

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
EXTRACT_SRC = os.path.join(REPO, "go", "llm.go")
POLISH_SRC = os.path.join(REPO, "src", "io", "github", "atfa", "lazytype", "PolishEngine.java")


def _read(path):
    with open(path, encoding="utf-8") as handle:
        return handle.read()


def _java_string(source, name):
    at = source.index(name)
    end = source.index(";", at)
    body = source[at:end]
    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', body)
    text = "".join(parts)
    return text.replace("\\n", "\n").replace('\\"', '"').replace("\\\\", "\\")


def shipped_extract():
    source = _read(EXTRACT_SRC)
    at = source.index("const systemPromptTemplate = `")
    start = at + len("const systemPromptTemplate = `")
    return source[start:source.index("`", start)]


def shipped_polish(level):
    source = _read(POLISH_SRC)
    name = {1: "LIGHT_RULES", 2: "MEDIUM_RULES", 3: "STRONG_RULES"}[level]
    return _java_string(source, "String " + name + " =")


def anchor_body(now):
    """锚点表的正文部分（不含规则编号与前缀缩进），与 go/llm.go 的 anchorLine 逐字对应。"""
    import datetime

    today = datetime.datetime.strptime(now, "%Y-%m-%d %H:%M")
    monday = today - datetime.timedelta(days=today.weekday())
    day = lambda n: (monday + datetime.timedelta(days=n)).strftime("%Y-%m-%d")  # noqa: E731
    next_friday = monday + datetime.timedelta(days=4)
    if next_friday.date() < today.date():
        next_friday += datetime.timedelta(days=7)
    return (
        "明天=" + (today + datetime.timedelta(days=1)).strftime("%Y-%m-%d")
        + "；后天=" + (today + datetime.timedelta(days=2)).strftime("%Y-%m-%d")
        + "；下周一=" + day(7) + "；本周五=" + next_friday.strftime("%Y-%m-%d")
        + "；下周三=" + day(9) + "；下周五=" + day(11) + "；下周末=" + day(12) + "。\n"
        "   「X天后 / X周后」= 今天加 X（三个月后≈"
        + (today + datetime.timedelta(days=90)).strftime("%Y-%m-%d") + "）；"
        "晚上8点=当天T20:00，半小时后=当前时间+30分钟。\n"
        "   某个星期几已经过去时，取下一个同名星期几。"
    )


def anchor_rule(now, week):
    return ("1. 现在是 " + now + "（本地时区，星期" + week + "）。换算相对时间先查锚点表，不要自己数天数：\n   "
            + anchor_body(now))


def extract_variants(now, week):
    base = shipped_extract()
    # shipped 变体直接取 go/llm.go 的现文，锚点表按参考时间生成：跑的就是 app 会发出去的那段。
    shipped = base.replace("{{NOW}}", now).replace("{{WEEK}}", week)
    frozen = "1. 现在是 {{NOW}}（本地时区，星期{{WEEK}}）。文中的相对时间（明天、下周三、晚上8点、半小时后）按此换算成绝对时间。"
    anchored = "1. 现在是 {{NOW}}（本地时区，星期{{WEEK}}）。换算相对时间先查锚点表，不要自己数天数：\n   {{ANCHOR}}"
    example_at = base.index("\n示例——输入：")
    no_example = base[:example_at].rstrip()

    compact_clause = (
        "\n\n输出格式：JSON 必须写在**一行**里，不要缩进换行；JSON 之后不要写任何文字、说明或代码块围栏。"
        "第一个字符是 {，最后一个字符是 }。"
    )
    variants = {
        "shipped": shipped.replace("{{ANCHOR}}", anchor_rule(now, week).split("\n", 1)[1]),
        "v1-current": base,
        "v2-no-example": no_example,
        "v3-anchor": base.replace(anchored, anchor_rule(now, week)),
        "v4-anchor-no-example": no_example.replace(anchored, anchor_rule(now, week)),
        "v5-facts-example": base[:example_at] + "\n" + (
            "facts 示例（发票）：[{\"q\":\"何时\",\"a\":\"2026-12-03\"},{\"q\":\"何人\",\"a\":\"深圳市海川科技有限公司\"},"
            "{\"q\":\"何事\",\"a\":\"云服务器年费\"},{\"q\":\"金额\",\"a\":\"价税合计 9116.00 元\"}]\n"
            "facts 示例（体检语音）：[{\"q\":\"何时\",\"a\":\"2027-03-12\"},{\"q\":\"何事\",\"a\":\"复查甲状腺结节\"},"
            "{\"q\":\"异常指标\",\"a\":\"甲状腺结节比去年略大\"}]"
        ) + base[example_at:],
        "v6-strict": base + compact_clause,
        "v7-anchor-strict": base.replace(anchored, anchor_rule(now, week)) + compact_clause,
    }
    return {name: text.replace("{{NOW}}", now).replace("{{WEEK}}", week) for name, text in variants.items()}


def polish_variants():
    light = shipped_polish(1)
    medium = shipped_polish(2)
    strong = shipped_polish(3)

    minimal = "删掉口头语、重复和自我更正，补标点，把同音错字和量词改对，其余字照抄。第一个字就是结果本身。"
    no_cap = medium.replace("结果的字数不超过原文的 1.2 倍，句数可以比原文少。", "句数可以比原文少。")
    if no_cap == medium:
        raise SystemExit("MEDIUM_RULES 的字数上限句变了，先更新 sweep/prompts.py")
    light_hard = light.replace(
        "只允许四种改动：", "口头语必须删干净，一个不留。只允许四种改动：", 1)
    if light_hard == light:
        raise SystemExit("LIGHT_RULES 的开头变了，先更新 sweep/prompts.py")
    strong_plain = strong.replace(
        "内容本身是并列或步骤时，", "不要写成 markdown 列表，即使内容本身是并列或步骤；")
    if strong_plain == strong:
        raise SystemExit("STRONG_RULES 的列表句变了，先更新 sweep/prompts.py")

    # 下面两个是已进代码的措辞的「未采用版本」对照；shipped-* 直接读 Java 现文。
    medium_tight = medium.replace("原文没说的内容一律不写。", "原文没说的内容一律不写。不要写开场白。")
    strong_tight = strong.replace("不超过原文的 1.3 倍", "不超过原文的 1.5 倍")

    return {
        "shipped-1": light,
        "shipped-2": medium,
        "shipped-3": strong,
        "medium-3-tight": medium_tight,
        "strong-3-tight": strong_tight,
        "light-1-shipped": light,
        "light-2-minimal": minimal,
        "light-3-hard": light_hard,
        "medium-1-shipped": medium,
        "medium-2-no-cap": no_cap,
        "strong-1-shipped": strong,
        "strong-2-plain": strong_plain,
    }
