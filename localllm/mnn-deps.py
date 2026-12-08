#!/usr/bin/env python3
"""Provide the pinned MNN 3.6.2 LLM runtime + public headers for the local-model shim.

Two sources, in order:
  1. a local cache (MNN_LLM_DEPS_SRC, default ~/lazytype/build) — the phone already has the
     exact release unpacked there, so a normal build copies instead of downloading ~200 MB;
  2. the pinned upstream release + source tarball, verified by SHA-256, like lazytype's
     tools/mnn-deps.py does (same version, same hashes).

Layout written under <target>:
  include/MNN/*.h, include/llm/*.hpp     headers for enote_llm.cpp
  lib/arm64-v8a/*.so                     engine + every shared object libllm.so declares

Nothing here is ours: the include/ and lib/ trees are third-party binaries, which is why the
whole deps/ directory is git-ignored and rebuilt on demand.

usage: mnn-deps.py [targetDir]
"""
import hashlib
import os
import shutil
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

RELEASE = ("https://github.com/alibaba/MNN/releases/download/3.6.2/"
           "mnn_3.6.2_android_armv7_armv8_cpu_opencl_vulkan.zip")
RELEASE_SHA = "0b4cc255964de1e3ac8dce75dce316699a0a28b914ecacb7bea8465666858ece"
SOURCE = "https://codeload.github.com/alibaba/MNN/tar.gz/refs/tags/3.6.2"
SOURCE_SHA = "3470ee82104c3c2b570ef581030e29956bb38f972c5f6cef51805ba8f41a40e5"
ZIP_ROOT = "mnn_3.6.2_android_armv7_armv8_cpu_opencl_vulkan/arm64-v8a/"
LIBS = ("libMNN.so", "libllm.so", "libMNN_Express.so", "libMNN_CL.so", "libMNN_Vulkan.so",
        "libMNNOpenCV.so", "libMNNAudio.so", "libc++_shared.so")
HEADERS = ("MNN-3.6.2/include/MNN/", "MNN-3.6.2/transformers/llm/engine/include/llm/")


def verified(path: Path, sha: str) -> bool:
    return path.is_file() and hashlib.file_digest(path.open("rb"), "sha256").hexdigest() == sha


def download(url: str, target: Path, sha: str) -> Path:
    if verified(target, sha):
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    temp = target.with_suffix(target.suffix + ".part")
    try:
        print("downloading", url)
        with urllib.request.urlopen(url, timeout=900) as src, temp.open("wb") as dst:
            shutil.copyfileobj(src, dst)
        if not verified(temp, sha):
            raise SystemExit("SHA-256 mismatch: " + target.name)
        os.replace(temp, target)
    finally:
        temp.unlink(missing_ok=True)
    return target


def from_cache(target: Path) -> bool:
    """Copy the pinned release out of an already-unpacked local MNN cache, if there is one."""
    src = Path(os.environ.get("MNN_LLM_DEPS_SRC", Path.home() / "lazytype" / "build"))
    headers = src / "deps" / "mnn-headers"
    libs = src / "mnn-libs" / "jni" / "arm64-v8a"
    if not (headers / "llm" / "llm.hpp").is_file() or not (libs / "libllm.so").is_file():
        return False
    shutil.copytree(headers / "include", target / "include", dirs_exist_ok=True)
    shutil.copytree(headers / "llm", target / "include" / "llm", dirs_exist_ok=True)
    (target / "lib" / "arm64-v8a").mkdir(parents=True, exist_ok=True)
    for name in LIBS:
        shutil.copy2(libs / name, target / "lib" / "arm64-v8a" / name)
    print("deps from local cache:", src)
    return True


def under(root: Path, relative: str) -> Path:
    """Join a member name onto root and refuse anything that escapes it (tar-slip guard)."""
    dst = (root / relative).resolve()
    if root.resolve() not in dst.parents and dst != root.resolve():
        raise SystemExit("refusing path outside deps dir: " + relative)
    return dst


def from_upstream(target: Path) -> None:
    work = target / "cache"
    release = download(RELEASE, work / "mnn_3.6.2_android_arm64.zip", RELEASE_SHA)
    with zipfile.ZipFile(release) as z:
        (target / "lib" / "arm64-v8a").mkdir(parents=True, exist_ok=True)
        for name in LIBS:
            under(target, "lib/arm64-v8a/" + name).write_bytes(z.read(ZIP_ROOT + name))
    source = download(SOURCE, work / "mnn_3.6.2.tar.gz", SOURCE_SHA)
    with tarfile.open(source) as t:
        members = [m for m in t.getmembers() if m.name.startswith(HEADERS)]
        for member in members:
            relative = member.name.split("MNN-3.6.2/", 1)[1]
            relative = relative.replace("transformers/llm/engine/include/llm/", "include/llm/")
            dst = under(target, relative)
            if member.isdir():
                dst.mkdir(parents=True, exist_ok=True)
            elif member.isfile():
                stream = t.extractfile(member)
                if stream is None:
                    raise SystemExit("unreadable member: " + member.name)
                dst.parent.mkdir(parents=True, exist_ok=True)
                dst.write_bytes(stream.read())


def main() -> int:
    target = Path(sys.argv[1] if len(sys.argv) > 1 else Path(__file__).parent / "deps")
    target.mkdir(parents=True, exist_ok=True)
    if (target / "include" / "llm" / "llm.hpp").is_file() and (target / "lib" / "arm64-v8a" / "libllm.so").is_file():
        print("deps already present:", target)
        return 0
    if not from_cache(target):
        from_upstream(target)
    print("deps ready:", target)
    return 0


if __name__ == "__main__":
    sys.exit(main())
