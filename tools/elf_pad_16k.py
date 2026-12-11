#!/usr/bin/env python3
"""把 arm64 .so 的 PT_LOAD 段重排成 16 KB 页可加载，原地改写文件。

为什么需要它：Google 从 Android 15 起要求 APK 里的原生库能在 16 KB 页的设备上跑，
检查器逐个 .so 看程序头——PT_LOAD 的 p_align 必须 ≥ 16384，且 (p_vaddr - p_offset)
要对 16384 取零。quickbird 的 opencv 4.5.3（2021 年、NDK r22 时代）两个条件都不满足：
p_align=0x1000，而且第二个 LOAD 段的 vaddr-offset=0x1000。其它 16 个库都是 0x4000 起步，
所以整个 APK 只有这一个不合规，系统每次启动都弹「此应用不符合 16 KB 对齐要求」。

怎么改：p_align 直接写 0x4000；offset 不整的话把该段的数据整体往后挪，挪到
off ≡ vaddr (mod 0x4000) 的第一个位置，中间填零。段内所有 section 的 sh_offset 以及
段之后的一切（shstrtab / symtab / 节头表）跟着平移同样的量——vaddr 一个都不动，
所以重定位、DT_* 里的地址都不用改，改的只是「文件里哪一页对应哪个 vaddr」。

代价是几 KB 的填充；换掉它要么下一个 300 MB 的官方 android sdk，要么放弃 16 KB。

用法：tools/elf_pad_16k.py lib/arm64-v8a/*.so …（已是 16 KB 合规的文件原样不动）
"""
import struct
import sys

PT_LOAD = 1
SHT_NOBITS = 8
NEW_ALIGN = 0x4000


def program_headers(d):
    phnum = struct.unpack_from("<H", d, 56)[0]
    phoff = struct.unpack_from("<Q", d, 32)[0]
    phentsize = struct.unpack_from("<H", d, 54)[0]
    return phoff, phnum, phentsize


def segments(d):
    """返回 [(index, offset, vaddr, filesz, align)]，只含 PT_LOAD。"""
    phoff, phnum, phentsize = program_headers(d)
    out = []
    for i in range(phnum):
        b = phoff + i * phentsize
        p_type, _flags, p_offset, p_vaddr, _pa, p_filesz, _msz, p_align = \
            struct.unpack_from("<IIQQQQQQ", d, b)
        if p_type == PT_LOAD:
            out.append((i, p_offset, p_vaddr, p_filesz, p_align))
    return out


def needs_fix(d):
    for _, off, vaddr, _fsz, align in segments(d):
        if align < NEW_ALIGN or (vaddr - off) % NEW_ALIGN:
            return True
    return False


def rewrite(path):
    with open(path, "rb") as f:
        d = bytearray(f.read())
    if d[:4] != b"\x7fELF" or d[4] != 2:
        raise SystemExit("%s: 只处理 ELF64" % path)
    if not needs_fix(d):
        return None

    segs = segments(d)
    # 每个 LOAD 段的目标偏移：满足 off ≡ vaddr (mod 16K) 的最小位置，且不许压到前一段。
    prev_end = 0
    moves = []          # [(old_offset, new_offset)]
    for idx, off, vaddr, filesz, _align in segs:
        want = vaddr % NEW_ALIGN
        new = off + ((want - off) % NEW_ALIGN)
        new = max(new, off, prev_end)
        new += (want - new) % NEW_ALIGN      # 上面取 max 可能又破坏同余，补回来
        moves.append((off, new))
        prev_end = new + filesz

    # 按 new 位置重排文件：先写不动的前缀，再逐段搬运。
    order = sorted(range(len(segs)), key=lambda k: moves[k][0])
    out = bytearray()
    cur = 0
    for k in order:
        off, new = moves[k]
        filesz = segs[k][3]
        if new > cur:
            out += bytes(new - cur)          # 填零，同时就是段间空隙
        out += d[off:off + filesz]
        cur = new + filesz
    # 段之后还有 section 的数据（shstrtab / symtab / 节头表）：整体平移。
    tail_from = segs[order[-1]][1] + segs[order[-1]][3]
    delta = moves[order[-1]][1] - moves[order[-1]][0]
    out += d[tail_from:]
    if len(out) != len(d) + delta:
        raise SystemExit("%s: 长度对不上 %d vs %d" % (path, len(out), len(d) + delta))

    def shift(offset):
        """旧文件偏移 -> 新文件偏移。段内的 section 要跟着自己那一段走，
        段之后的（shstrtab / symtab）统一平移 delta，前缀不变。漏掉段内那一档的话
        .dynstr/.rela 会指到零填充上，dlopen 直接失败。"""
        for k in order:
            off, new = moves[k]
            if off <= offset < off + segs[k][3]:
                return offset - off + new
        return offset + delta if offset >= tail_from else offset

    # 程序头：所有 p_offset 都按同一套映射改写（DYNAMIC / NOTE / RELRO 虽不是
    # PT_LOAD，它们的数据也在被搬的那一段里，不改就会跟节头表对不上），
    # p_align 只对 PT_LOAD 有意义。
    phoff, phnum, phentsize = program_headers(d)
    for i in range(phnum):
        b = phoff + i * phentsize
        p_type, _flags, p_offset = struct.unpack_from("<IIQ", out, b)
        if p_offset:
            struct.pack_into("<Q", out, b + 8, shift(p_offset))
        if p_type == PT_LOAD:
            struct.pack_into("<Q", out, b + 48, NEW_ALIGN)

    # 节头表：sh_off 在段之后的一律平移 delta（NOBITS 段的 offset 无意义，跟着走无害）。
    shoff = struct.unpack_from("<Q", out, 40)[0]
    shnum = struct.unpack_from("<H", out, 60)[0]
    shentsize = struct.unpack_from("<H", out, 58)[0]
    # 节头表自己也在段后的平移区里：得按**新**位置去改条目，按旧位置改会把
    # 平移后的空字节当成节头写一遍，症状是 section 名字全成乱码。
    if shoff >= tail_from:
        shoff += delta
    for i in range(shnum):
        b = shoff + i * shentsize
        sh_offset = struct.unpack_from("<Q", out, b + 24)[0]
        if sh_offset:
            struct.pack_into("<Q", out, b + 24, shift(sh_offset))
    struct.pack_into("<Q", out, 40, shoff)

    with open(path, "wb") as f:
        f.write(out)
    return [(o, n) for o, n in moves if o != n]


if __name__ == "__main__":
    for p in sys.argv[1:]:
        moved = rewrite(p)
        if moved is None:
            print("already 16K ok: %s" % p)
        else:
            print("repacked %s: %s" % (p, ", ".join("%#x->%#x" % m for m in moved)))
