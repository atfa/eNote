#!/usr/bin/env python3
"""把一组 .so 的 libc++ 依赖改指向另一个 soname（原地等长替换，不动任何布局）。

为什么要有两份 libc++：APK 里两个消费者要的东西对不上——
  * quickbird 的 opencv 4.5.3 要 `__sfp_handle_exceptions`（只有较新的 NDK libc++ 有）
  * MNN 3.6.2 那套预编译库要 sstream / filebuf / `__libcpp_verbose_abort` 一族的
    VTT/VTV 与实现（只有 MNN 时代的 libc++ 有）
手机上 10 份平台 libc++（libc++_shared_n1..n10）里没有一份同时满足两边，所以只能两份都带：
`libc++_shared.so`（新，给 opencv）+ `libcxx_shared.so`（MNN 时代那份，给 MNN 全家）。

实现上只是把 .dynstr 里那 16 字节的 soname 字符串等长替换掉，因此：
  * 文件大小不变，段/节偏移全不变（也不用重跑 16 KB 对齐）
  * 幂等：再跑一次找不到旧名字，什么都不做
要求新旧名字等长；不等长就报错，别自己想办法塞字符串——那要动 .dynstr 布局。

用法：tools/elf_libcxx_alias.py [--from OLD --to NEW] file.so …
"""
import struct
import sys

SHT_STRTAB = 3


def dynstr_range(d):
    shoff = struct.unpack_from("<Q", d, 40)[0]
    shnum = struct.unpack_from("<H", d, 60)[0]
    shentsize = struct.unpack_from("<H", d, 58)[0]
    for i in range(shnum):
        b = shoff + i * shentsize
        if struct.unpack_from("<I", d, b + 4)[0] == SHT_STRTAB:
            off = struct.unpack_from("<Q", d, b + 24)[0]
            size = struct.unpack_from("<Q", d, b + 32)[0]
            return off, off + size
    return None, None


def alias(path, old, new):
    if len(old) != len(new):
        raise SystemExit("%s: 新旧名字要等长（%d vs %d）" % (path, len(old), len(new)))
    with open(path, "rb") as f:
        d = bytearray(f.read())
    lo, hi = dynstr_range(d)
    if lo is None:
        return 0
    pat = old.encode() + b"\0"
    n = 0
    i = lo
    while True:
        i = d.find(pat, i, hi)
        if i < 0:
            break
        d[i:i + len(pat)] = new.encode() + b"\0"
        n += 1
        i += len(pat)
    if n:
        with open(path, "wb") as f:
            f.write(bytes(d))
    return n


if __name__ == "__main__":
    args = sys.argv[1:]
    old, new = "libc++_shared.so", "libcxx_shared.so"
    if args and args[0] == "--from":
        old, args = args[1], args[2:]
        new = args[0]
        args = args[1:]
    for p in args:
        n = alias(p, old, new)
        print("%s: %s" % (p, "%d 处依赖改指 %s" % (n, new) if n else "无需改动"))
