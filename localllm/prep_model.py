#!/usr/bin/env python3
"""Prepare a text-only working copy of an MNN LLM model directory.

The downloaded exports keep the vision tower's llm_config.json verbatim while shipping no
visual.mnn / visual.mnn.weight, so the engine builds the multimodal pipeline and fails to load.
Borrowed from lazytype's PolishModel.patchModelConfig: is_visual=false, drop has_deepstack and
every vision_* / image_* key.

Weights are symlinked (read-only), only the small config/tokenizer files are copied, so this
costs no extra disk and never touches the Download backup.

usage: prep_model.py <srcDir> <dstDir>
"""
import json
import os
import shutil
import sys
from pathlib import Path

BIG = ("llm.mnn.weight", "llm.mnn", "llm.mnn.json", "tokenizer.txt", "tokenizer.mtok")


def patch(cfg: Path) -> dict:
    data = json.loads(cfg.read_text(encoding="utf-8"))
    data["is_visual"] = False
    data.pop("has_deepstack", None)
    dropped = [k for k in list(data) if k.startswith("vision_") or k.startswith("image_")
               or k == "visual_image_size"]
    for k in dropped:
        data.pop(k)
    cfg.write_text(json.dumps(data, ensure_ascii=False, indent=4), encoding="utf-8")
    return {"is_visual": data["is_visual"], "dropped": dropped}


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    if not (src / "llm_config.json").is_file():
        print("not a model dir (no llm_config.json):", src, file=sys.stderr)
        return 1
    dst.mkdir(parents=True, exist_ok=True)
    for entry in sorted(src.iterdir()):
        if entry.name in ("README.md", "lazytype-model.json", "export_args.json"):
            continue
        target = dst / entry.name
        target.unlink(missing_ok=True)
        if entry.name in BIG and entry.stat().st_size > 4 << 20:
            target.symlink_to(entry)
        else:
            shutil.copy2(entry, target)
    info = patch(dst / "llm_config.json")
    print("prepped", dst)
    print("  is_visual:", info["is_visual"], "| dropped vision keys:", len(info["dropped"]))
    for entry in sorted(dst.iterdir()):
        print("  %-18s %10d %s" % (entry.name, entry.stat().st_size,
                                   "-> " + os.readlink(entry) if entry.is_symlink() else ""))
    return 0


if __name__ == "__main__":
    sys.exit(main())
