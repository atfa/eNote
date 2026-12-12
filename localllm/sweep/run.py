"""Sweep runner for the two local-LLM features.

One JSONL per task holds every finished run, keyed by (prompt, config, case, repeat). Re-running
a sweep only executes the combinations that are not in the file yet, so a stage can be widened
after reading its first results.

    python3 localllm/sweep/run.py run extract --prompts v1-current --configs '{"temperature":0}' \
        --cases chat-relative,invoice-ocr --out localllm/sweep/out/extract.jsonl
    python3 localllm/sweep/run.py run polish --levels 1,2,3 --prompts light-1-shipped \
        --configs '{"temperature":0.2}' --out localllm/sweep/out/polish.jsonl
    python3 localllm/sweep/run.py report extract --runs localllm/sweep/out/extract.jsonl
"""
import argparse
import hashlib
import json
import os
import subprocess
import sys
import threading
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import prompts as promptlib  # noqa: E402
import score  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
LOCAL = os.path.dirname(HERE)
REPO = os.path.dirname(LOCAL)
MODEL = os.path.join(LOCAL, "work", "q35-2b")
RUNNER = os.path.join(LOCAL, "bench", "llm-run-ndk")
JNILIBS = os.path.join(REPO, "jniLibs", "arm64-v8a")
LIBS = JNILIBS + ":" + os.path.join(LOCAL, "deps", "lib", "arm64-v8a")
NOW = "2026-12-12 10:00"
WEEK = "六"

_lock = threading.Lock()


def extract_cases():
    folder = os.path.join(HERE, "cases", "extract")
    gold = json.load(open(os.path.join(folder, "gold.json"), encoding="utf-8"))
    cases = {}
    for name in gold["cases"]:
        with open(os.path.join(folder, name + ".txt"), encoding="utf-8") as handle:
            cases[name] = handle.read().strip()
    return {name: (text, gold["cases"][name]) for name, text in cases.items()}


def polish_cases():
    cases = []
    path = os.path.join(HERE, "cases", "polish.tsv")
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            if line.startswith("#") or not line.strip():
                continue
            source, gold = line.rstrip("\n").split("\t")
            cases.append((source, gold))
    return cases


def run_engine(system_text, user_text, config, max_tokens=512, threads=4):
    args = [RUNNER, MODEL, "-" if not system_text else write_temp(system_text),
            write_temp(user_text), str(max_tokens), str(threads), config]
    env = dict(os.environ, LD_PRELOAD=os.path.join(JNILIBS, "libcxx_shared.so"), LD_LIBRARY_PATH=LIBS)
    done = subprocess.run(args, capture_output=True, text=True, env=env)
    if done.returncode != 0:
        raise RuntimeError("llm-run 失败: " + done.stderr[-400:])
    first, _, body = done.stdout.partition("\n")
    return json.loads(first), body.rstrip("\n")


_temp_seq = [0]
_temp_dir = os.path.join(HERE, "out", "tmp")


def write_temp(text):
    # 带上 pid：两个 sweep 并行跑时共用序号会让 A 的提示词被 B 读走（实测串过一次，整批作废）。
    os.makedirs(_temp_dir, exist_ok=True)
    _temp_seq[0] += 1
    path = os.path.join(_temp_dir, "case-%d-%d.txt" % (os.getpid(), _temp_seq[0]))
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(text)
    return path


def key_of(record):
    return hashlib.sha256(json.dumps(
        [record["task"], record["prompt"], record["config"], record["case"], record["repeat"]],
        sort_keys=True).encode()).hexdigest()


def load_runs(path):
    if not os.path.exists(path):
        return {}
    records = {}
    with open(path, encoding="utf-8") as handle:
        for line in handle:
            if line.strip():
                record = json.loads(line)
                records[key_of(record)] = record
    return records


def append(path, record):
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    with _lock, open(path, "a", encoding="utf-8") as handle:
        handle.write(json.dumps(record, ensure_ascii=False) + "\n")


def command_run(args):
    configs = [json.loads(text) for text in args.configs]
    jobs = []
    if args.task == "extract":
        cases = extract_cases()
        variants = promptlib.extract_variants(NOW, WEEK)
        for name in args.prompts:
            for case in (args.cases.split(",") if args.cases else cases):
                for config in configs:
                    for repeat in range(args.repeats):
                        jobs.append({
                            "task": "extract", "prompt": name, "system": variants[name],
                            "case": case, "source": cases[case][0], "gold": cases[case][1],
                            "config": json.dumps(config, sort_keys=True), "repeat": repeat,
                            "max_tokens": args.max_tokens,
                        })
    else:
        cases = polish_cases()
        variants = promptlib.polish_variants()
        for level in [int(part) for part in args.levels.split(",")]:
            for name in [n for n in args.prompts if level_of(n) == level]:
                for index, (source, gold) in enumerate(cases):
                    for config in configs:
                        for repeat in range(args.repeats):
                            jobs.append({
                                "task": "polish", "level": level, "prompt": name, "system": variants[name],
                                "case": "draft-%02d" % index, "source": source, "gold": gold,
                                "config": json.dumps(config, sort_keys=True), "repeat": repeat,
                                "max_tokens": max(96, min(512, len(source) * 3 // 2)),
                            })

    done = load_runs(args.out)
    todo = [job for job in jobs if key_of(job) not in done]
    print("jobs=%d cached=%d run=%d configs=%s" % (
        len(jobs), len(jobs) - len(todo), len(todo), args.configs), flush=True)

    def one(job):
        stats, body = run_engine(job["system"], job["source"], job["config"], job["max_tokens"], args.threads)
        record = dict(job, stats=stats, reply=body)
        record["score"] = (score.score_extract(job["gold"], body, job["source"]) if job["task"] == "extract"
                           else score.score_polish(job["level"], job["source"], job["gold"], body))
        append(args.out, record)
        print("  %-22s %-28s %s" % (job["prompt"], job["case"], json.dumps(
            {k: v for k, v in record["score"].items() if k in ("ok", "error", "accepted", "content_recall")},
            ensure_ascii=False)), flush=True)

    with ThreadPoolExecutor(max_workers=args.jobs) as pool:
        list(pool.map(one, todo))


def level_name(level):
    return {1: "light", 2: "medium", 3: "strong"}[level]


def level_of(name):
    """档位从变体名里认：light-*/medium-*/strong-*/shipped-1|2|3。"""
    for level, prefix in ((1, "light"), (2, "medium"), (3, "strong")):
        if name.startswith(prefix):
            return level
    if name.startswith("shipped-"):
        return int(name.split("-", 1)[1])
    return 0


def config_label(text):
    try:
        cfg = json.loads(text)
    except Exception:  # noqa: BLE001 - a label, not a decision
        return text[:40]
    parts = []
    if "temperature" in cfg:
        parts.append("t%g" % cfg["temperature"])
    if "topP" in cfg:
        parts.append("top%g" % cfg["topP"])
    if "min_p" in cfg:
        parts.append("min%g" % cfg["min_p"])
    if "penalty" in cfg:
        parts.append("pen%g" % cfg["penalty"])
    return " ".join(parts) or "default"


def command_report(args):
    records = list(load_runs(args.runs).values())
    if not records:
        print("没有记录")
        return
    groups = {}
    for record in records:
        groups.setdefault((record["prompt"], config_label(record["config"])), []).append(record)
    if records[0]["task"] == "extract":
        print("prompt          cfg                 json  todo   due  time facts novel chat pretty gen")
        for (prompt, label), items in sorted(groups.items()):
            ok = [r for r in items if r["score"]["ok"]]
            n = len(items)
            cells = [
                "%-15s" % prompt, "%-18s" % label, "%2d/%-2d" % (len(ok), n),
                "%2d/%-2d" % (sum(r["score"]["todo_hit"] for r in ok), sum(r["score"]["todo_need"] for r in ok)),
                "%2d/%-2d" % (sum(r["score"]["due_ok"] for r in ok), sum(r["score"]["due_need"] for r in ok)),
                "%2d/%-2d" % (sum(r["score"]["time_ok"] for r in ok), sum(r["score"]["time_need"] for r in ok)),
                "%2d/%-2d" % (sum(r["score"]["facts_hit"] for r in ok), sum(r["score"]["facts_need"] for r in ok)),
                "%3d" % sum(len(r["score"]["novel_numbers"]) for r in ok),
                "%4d" % sum(1 for r in ok if r["score"]["chatter"] > 40),
                "%4d" % sum(1 for r in ok if r["score"]["pretty"] > 0),
                "%3.0f" % (sum(r["stats"].get("genTokens", 0) for r in items) / n),
            ]
            print(" ".join(cells))
    else:
        print("prompt              L guard  recall novel  fill punct   len   sim  meta cbalk")
        for (prompt, label), items in sorted(groups.items()):
            n = len(items)
            print("%-18s %s %3d/%-2d %6.1f %5.1f %5.2f %5.2f %5.2f %5.2f %5d %5d" % (
                prompt, label,
                sum(1 for r in items if r["score"]["accepted"]), n,
                100 * sum(r["score"]["content_recall"] for r in items) / n,
                100 * sum(r["score"]["novel_ratio"] for r in items) / n,
                sum(r["score"]["filler_rate"] for r in items) / n,
                sum(r["score"]["punct"] for r in items) / n,
                sum(r["score"]["len_ratio"] for r in items) / n,
                sum(r["score"]["similarity"] for r in items) / n,
                sum(1 for r in items if r["score"]["meta_talk"]),
                sum(1 for r in items if r["score"]["verbatim"])))
    if not args.detail:
        return
    print()
    for (prompt, label), items in sorted(groups.items()):
        print("==", prompt, label)
        for record in sorted(items, key=lambda r: (r["case"], r["repeat"])):
            flags = []
            if not record["score"].get("ok", True) or record["score"].get("error"):
                flags.append("FAIL:" + str(record["score"].get("error"))[:40])
            if record["score"].get("missing"):
                flags.append("miss=" + ",".join(record["score"]["missing"]))
            if record["score"].get("novel_numbers"):
                flags.append("novel=" + ",".join(record["score"]["novel_numbers"][:6]))
            if record["score"].get("spurious"):
                flags.append("extra=" + "|".join(t[:14] for t in record["score"]["spurious"][:3]))
            if record["score"].get("todos_forbidden"):
                flags.append("TODOS-FORBIDDEN")
            print("   %-14s %s" % (record["case"], " ".join(flags) or "-"))


def command_rescore(args):
    records = list(load_runs(args.runs).values())
    for record in records:
        record["score"] = (score.score_extract(record["gold"], record["reply"], record["source"])
                           if record["task"] == "extract"
                           else score.score_polish(record["level"], record["source"], record["gold"], record["reply"]))
    with open(args.runs, "w", encoding="utf-8") as handle:
        for record in records:
            handle.write(json.dumps(record, ensure_ascii=False) + "\n")
    print("rescore %d" % len(records))


def main():
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="command", required=True)
    run = sub.add_parser("run")
    run.add_argument("task", choices=["extract", "polish"])
    run.add_argument("--prompts", nargs="+", default=None)
    run.add_argument("--configs", nargs="+", required=True)
    run.add_argument("--cases", default="")
    run.add_argument("--levels", default="1,2,3")
    run.add_argument("--repeats", type=int, default=1)
    run.add_argument("--max-tokens", type=int, default=512)
    run.add_argument("--threads", type=int, default=4)
    run.add_argument("--jobs", type=int, default=1)
    run.add_argument("--out", required=True)
    rescore = sub.add_parser("rescore")
    rescore.add_argument("task", choices=["extract", "polish"])
    rescore.add_argument("--runs", required=True)
    report = sub.add_parser("report")
    report.add_argument("task", choices=["extract", "polish"])
    report.add_argument("--runs", required=True)
    report.add_argument("--detail", action="store_true")
    args = parser.parse_args()
    if args.command == "run":
        command_run(args)
    elif args.command == "rescore":
        command_rescore(args)
    else:
        command_report(args)


if __name__ == "__main__":
    main()
