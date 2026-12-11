#!/usr/bin/env python3
"""Fetch the pinned Sime engine source and its runtime model bundle.

Third-party sources stay out of the source tree, matching how the MNN headers are
handled: the archive is downloaded once, verified against a pinned SHA-256, and
unpacked into the build directory. Only include/, src/, LICENSE and the two runtime
model files are extracted.
"""
import hashlib
import os
from pathlib import Path
import shutil
import sys
import tarfile
import urllib.request

COMMIT = '57aefac2636a25511ade9c5b18b2a01eb48637da'
ARCHIVE = 'https://github.com/Ismantic/Sime/archive/' + COMMIT + '.tar.gz'
ARCHIVE_SHA = 'f6079e834d3d7bc3eb2baf6fda2130ababac91de3ccb1520f5c4aeb169551a6e'
ROOT = 'Sime-' + COMMIT
WANTED = ('include/', 'src/', 'LICENSE', 'save/sime.dict', 'save/sime.cnt')

cache, work = map(Path, sys.argv[1:])
cache.mkdir(parents=True, exist_ok=True)
work.mkdir(parents=True, exist_ok=True)


def valid(path):
    return path.is_file() and hashlib.file_digest(path.open('rb'), 'sha256').hexdigest() == ARCHIVE_SHA


archive = cache / 'sime-src.tar.gz'
if not valid(archive):
    temp = archive.with_suffix('.tar.gz.part')
    try:
        with urllib.request.urlopen(ARCHIVE, timeout=300) as src, temp.open('wb') as dst:
            shutil.copyfileobj(src, dst)
        os.replace(temp, archive)
    finally:
        temp.unlink(missing_ok=True)
if not valid(archive):
    raise SystemExit('SHA-256 mismatch: ' + str(archive))

out = work / 'sime'
if out.is_dir():
    shutil.rmtree(out)
out.mkdir()
with tarfile.open(archive) as tar:
    for member in tar.getmembers():
        if not member.isfile():
            continue
        name = member.name[len(ROOT) + 1:] if member.name.startswith(ROOT + '/') else member.name
        if not name.startswith(WANTED):
            continue
        target = out / name
        target.parent.mkdir(parents=True, exist_ok=True)
        source = tar.extractfile(member)
        if source is not None:
            target.write_bytes(source.read())
print(out)
