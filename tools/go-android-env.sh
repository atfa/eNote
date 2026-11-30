#!/data/data/com.termux/files/usr/bin/bash
# 在「Play 商店版 Termux」上让 go 命令可用（按需 source，不影响普通机器 / F-Droid）：
#
#   . tools/go-android-env.sh
#   ./build.sh
#
# 为什么需要：Google Play 版 Termux 的 SELinux 上下文是 untrusted_app（不是
# untrusted_app_25/27），应用数据目录里的文件**不能直接 exec**。termux-exec 用
# `/system/bin/linker64 <真程序> <参数...>` 绕过限制，但有两个副作用：
#
#   1. Go 的 runtime 直接读栈上的 argv（bionic 只替 C 程序把多出来的第一项丢掉），
#      于是每个 Go 程序都多一个 os.Args[1] == 自己的绝对路径。`go version` 会报
#      「go /data/.../bin/go: unknown command」，`gofmt x.go` 会把 gofmt 自己当文件读。
#      本脚本预加载一个小 .so，在 Go 程序启动前把这一项删掉（只对 Go 二进制生效）。
#   2. Go 的 os/exec 走裸 syscall，绕过 termux-exec，spawn 工具链时 EACCES。
#      所以 GOFLAGS 里加 `-toolexec=/system/bin/linker64`（系统 linker 可以 exec），
#      cgo 的 CC/CXX 则经 `/system/bin/sh` 转一手（sh 里有 termux-exec）。
#
# `go test` 要跑测试二进制，还得自己加 -exec：
#   go test -exec=/system/bin/linker64 ./...
# 本脚本在交互 shell 里定义一个 gotest 函数代劳。
#
# 这些都是「Android + Play 商店版 Termux」的补丁；普通 Linux / macOS 上别 source。

if [ -z "${PREFIX:-}" ] || [ ! -x "$PREFIX/bin/go" ]; then
  echo "go-android-env: 找不到 \$PREFIX/bin/go，这脚本只给 Termux 用" >&2
  return 1 2>/dev/null || exit 1
fi

# GOROOT：go 自己算不出来（os.Executable() 在 Android 上指向 linker64），
# 从 $PREFIX/bin/go 这个符号链接反推。
_goa_bin=$(readlink -f "$PREFIX/bin/go")
export GOROOT=${GOROOT:-$(dirname "$(dirname "$_goa_bin")")}
unset _goa_bin

_goa_dir=${TMPDIR:-$PREFIX/tmp}/enote-go-android
mkdir -p "$_goa_dir"

if [ ! -f "$_goa_dir/libargvfix.so" ] || [ "${1:-}" = "--rebuild" ]; then
  cat > "$_goa_dir/argvfix.c" <<'EOF'
// termux-exec 把 argv 变成 [orig_argv0, real_exe_path, args...]；bionic 替 C 程序
// 丢掉第一项，Go 的 runtime 不会。这里在 Go 程序启动（constructor）时把数组整体
// 左移一位并把 argc 减一，只对 argv[1] 是 Go 二进制的情况动手。
#define _GNU_SOURCE
#include <fcntl.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

extern char **environ;

static int is_go_binary(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    unsigned char eh[64];
    if (pread(fd, eh, sizeof eh, 0) != (ssize_t)sizeof eh) { close(fd); return 0; }
    if (memcmp(eh, "\177ELF", 4) != 0 || eh[4] != 2) { close(fd); return 0; }
    struct stat st;
    if (fstat(fd, &st) != 0 || st.st_size <= 0 || st.st_size > (64LL << 20)) {
        close(fd);
        return 0;
    }
    static const char magic[] = "\xff Go buildinf:";
    const size_t mlen = sizeof magic - 1;
    char buf[262144 + 32];
    size_t keep = 0;
    off_t off = 0;
    int found = 0;
    while (off < st.st_size) {
        ssize_t n = pread(fd, buf + keep, 262144, off);
        if (n <= 0) break;
        off += n;
        size_t total = keep + (size_t)n;
        if (memmem(buf, total, magic, mlen)) { found = 1; break; }
        keep = mlen - 1;
        if (total < keep) keep = total;
        memmove(buf, buf + total - keep, keep);
    }
    close(fd);
    return found;
}

__attribute__((constructor)) static void argvfix_ctor(void) {
    if (!environ) return;
    char **end = environ - 1; /* argv 的 NULL 终止符紧挨着 envp[0] */
    if (*end != NULL) return;
    char **p = end - 1;
    long count = 0;
    while (count < 4096 && *p != NULL && (uintptr_t)*p > (uintptr_t)p) { p--; count++; }
    if (count < 2 || count > 4096) return;
    uint64_t word = *(uint64_t *)p;
    if ((word & 0xffffffffu) != (uint64_t)count || (word >> 32) != 0) return;
    char *exe = *(p + 2); /* argv[1]：termux-exec 塞进来的真程序路径 */
    if (!exe || exe[0] != '/') return;
    if (!is_go_binary(exe)) return;
    for (char **q = p + 1; q < end - 1; q++) *q = *(q + 1);
    *(uint64_t *)p = (uint64_t)(count - 1);
    /* Go 的 sysargs() 从 argv[argc+1] 开始扫到 NULL 再取 auxv；argv 少一项后
       少扫一格，把 envp[0] 复制进原来的终止符位置，长度就对上了。 */
    if (environ[0] != NULL) *end = environ[0];
}
EOF
  echo "go-android-env: 编译 libargvfix.so" >&2
  clang -O2 -fPIC -shared "$_goa_dir/argvfix.c" -o "$_goa_dir/libargvfix.so" \
    || { echo "go-android-env: 编译失败（需要 clang）" >&2; return 1 2>/dev/null || exit 1; }
fi

# termux-exec 必须排在前面（它负责 exec 本身），argvfix 跟在后面。
case ":${LD_PRELOAD:-}:" in
  *":$_goa_dir/libargvfix.so:"*) ;;
  *) export LD_PRELOAD="$PREFIX/lib/libtermux-exec.so:$_goa_dir/libargvfix.so${LD_PRELOAD:+:$LD_PRELOAD}" ;;
esac

_goa_flags="-buildvcs=false -toolexec=/system/bin/linker64"
case " ${GOFLAGS:-} " in
  *" $_goa_flags "*) ;;
  *) export GOFLAGS="$_goa_flags${GOFLAGS:+ $GOFLAGS}" ;;
esac
unset _goa_flags

# cgo 调的是 $PREFIX/bin/aarch64-linux-android-clang（bash 脚本，不能直接 exec），
# 经 /system/bin/sh 转一手；sh 里也预加载了 termux-exec，能正常 exec 它。
_goa_cc=$PREFIX/bin/aarch64-linux-android-clang
_goa_cxx=$PREFIX/bin/aarch64-linux-android-clang++
[ -x "$_goa_cc" ]  && export CC="/system/bin/sh -c 'exec $_goa_cc \"\$@\"' sh"
[ -x "$_goa_cxx" ] && export CXX="/system/bin/sh -c 'exec $_goa_cxx \"\$@\"' sh"
unset _goa_cc _goa_cxx

# go test 的测试二进制也要经 linker 起，-exec 不能进 GOFLAGS（build 不认这个 flag）。
gotest() { go test -exec=/system/bin/linker64 "$@"; }
export -f gotest 2>/dev/null || true

if command -v go >/dev/null 2>&1; then
  _goa_v=$(go version 2>&1)
  case "$_goa_v" in
    *"unknown command"*|*"Permission denied"*|*"cannot find GOROOT"*)
      echo "go-android-env: go 还是不可用：$_goa_v" >&2 ;;
    *) echo "go-android-env: $_goa_v（GOROOT=$GOROOT）" >&2 ;;
  esac
  unset _goa_v
fi
