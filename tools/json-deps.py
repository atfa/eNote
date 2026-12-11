#!/usr/bin/env python3
"""Fetch the reference org.json implementation the host tests need.

Android ships org.json in the framework, so the app itself needs nothing extra; the SDK's android.jar,
though, only carries the stubs, and the tests run on a desktop JVM. This jar is put on the *test*
classpath ahead of android.jar so PolishModel's config rewrite can be exercised for real.
"""
import hashlib
import os
import shutil
import sys
import urllib.request
from pathlib import Path

cache, work = map(Path, sys.argv[1:])
cache.mkdir(parents=True, exist_ok=True)
work.mkdir(parents=True, exist_ok=True)
URL = "https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar"
SHA = "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed"

path = cache / "json-20240303.jar"
if not path.is_file() or hashlib.file_digest(path.open("rb"), "sha256").hexdigest() != SHA:
    temp = path.with_suffix(".jar.part")
    try:
        with urllib.request.urlopen(URL, timeout=90) as src, temp.open("wb") as dst:
            shutil.copyfileobj(src, dst)
        if hashlib.file_digest(temp.open("rb"), "sha256").hexdigest() != SHA:
            raise ValueError("SHA-256 mismatch")
        os.replace(temp, path)
    finally:
        temp.unlink(missing_ok=True)
shutil.copyfile(path, work / "json.jar")