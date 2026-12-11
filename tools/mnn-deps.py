#!/usr/bin/env python3
"""Fetch and verify the prebuilt MNN LLM runtime used by the polish layer, plus the matching public headers.

The APK keeps the arm64 copies of the prebuilt engine and every shared object libllm.so declares:
libMNN.so (runtime), libllm.so (Transformer::Llm), libMNN_Express.so, the OpenCL/Vulkan/OpenCV/audio
backend stubs it links by name, and libc++_shared.so. Inference itself is CPU-only; a backend library is
inert unless a backend is requested. The armeabi-v7a copy is dropped: the APK stays arm64-only, matching
the bundled sherpa-onnx runtime.

Headers are extracted from the pinned 3.6.2 source tarball into the build cache instead of being vendored
in the repository, so the source tree only holds code we own and the engine version stays in one place.
"""
import hashlib
import os
import shutil
import sys
import tarfile
import urllib.request
import zipfile
from pathlib import Path

RELEASE = "https://github.com/alibaba/MNN/releases/download/3.6.2/mnn_3.6.2_android_armv7_armv8_cpu_opencl_vulkan.zip"
RELEASE_SHA = "0b4cc255964de1e3ac8dce75dce316699a0a28b914ecacb7bea8465666858ece"
SOURCE = "https://codeload.github.com/alibaba/MNN/tar.gz/refs/tags/3.6.2"
SOURCE_SHA = "3470ee82104c3c2b570ef581030e29956bb38f972c5f6cef51805ba8f41a40e5"
ROOT = "mnn_3.6.2_android_armv7_armv8_cpu_opencl_vulkan/arm64-v8a/"
LIBS = (
    "libMNN.so", "libllm.so", "libMNN_Express.so",
    "libMNN_CL.so", "libMNN_Vulkan.so", "libMNNOpenCV.so", "libMNNAudio.so",
    "libc++_shared.so",
)
# Public headers the JNI shim needs; the rest of the engine sources buy nothing here.
HEADERS = ("MNN-3.6.2/include/MNN/", "MNN-3.6.2/transformers/llm/engine/include/llm/")

cache, work = map(Path, sys.argv[1:])
cache.mkdir(parents=True, exist_ok=True)
work.mkdir(parents=True, exist_ok=True)


def verified(path, sha):
    return path.is_file() and hashlib.file_digest(path.open("rb"), "sha256").hexdigest() == sha


def download(url, target, sha):
    if verified(target, sha):
        return target
    temp = target.with_suffix(target.suffix + ".part")
    try:
        with urllib.request.urlopen(url, timeout=600) as src, temp.open("wb") as dst:
            shutil.copyfileobj(src, dst)
        if not verified(temp, sha):
            raise ValueError("SHA-256 mismatch: " + target.name)
        os.replace(temp, target)
    finally:
        temp.unlink(missing_ok=True)
    return target


release = download(RELEASE, cache / "mnn_3.6.2_android_arm64.zip", RELEASE_SHA)
with zipfile.ZipFile(release) as z:
    for name in LIBS:
        target = work.parent / "jni" / "arm64-v8a" / name
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(z.read(ROOT + name))

headers = cache / "mnn-headers"
marker = headers / "llm" / "llm.hpp"
if not marker.is_file():
    source = download(SOURCE, cache / "mnn_3.6.2.tar.gz", SOURCE_SHA)
    with tarfile.open(source) as t:
        members = [m for m in t.getmembers() if m.name.startswith(HEADERS)]
        headers.mkdir(parents=True, exist_ok=True)
        for member in members:
            relative = member.name.split("MNN-3.6.2/", 1)[1]
            relative = relative.replace("transformers/llm/engine/include/llm/", "llm/")
            target = headers / relative
            if member.isdir():
                target.mkdir(parents=True, exist_ok=True)
            elif member.isfile():
                stream = t.extractfile(member)
                if stream is None:
                    raise ValueError("unreadable member: " + member.name)
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(stream.read())
