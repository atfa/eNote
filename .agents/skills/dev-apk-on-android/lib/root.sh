# shellcheck shell=sh
# One root abstraction for every script in this skill.
#
# Root is optional. A real root (su/sudo/self) buys: silent `pm install`, `am start`,
# `logcat`, `dumpsys`, `screencap`, and reading the app's private files. Without it
# everything still builds and signs; installing degrades to one tap in the system installer.
#
# Shizuku's `rish` is a third case, not root: it runs as shell (uid 2000), so `pm install`
# from /data/local/tmp and `am`/`input`/`dumpsys`/`screencap` work, but app-private files
# and the virtual display do not. `have_root` treats it as usable for driving; `real_root`
# is the test for the parts that genuinely need uid 0.
#
#   have_root              -> true when some form of root works (rish included)
#   real_root              -> true only for su | sudo | self
#   asroot "cmd"           -> run one command string as root (am, pm, dumpsys, settings...)
#   asroot_global "cmd"    -> same, inside the global mount namespace. Required for anything
#                             that touches /data/data/<pkg>: on KernelSU/Magisk a plain
#                             `su -c` can see a *shadow* /data/data whose writes never reach
#                             the app, and a root-created file that lands in the real dir must
#                             be chmod 644 or the app cannot read it.
#   root_desc              -> short human description for logs
#
# ROOT is cached: su | sudo | rish | self | none

ROOT=

detect_root() {
  [ -n "$ROOT" ] && return 0
  if [ "${APK_NO_ROOT:-0}" = 1 ]; then    # pretend there is no root (for testing the fallback)
    ROOT=none
  elif [ "$(id -u)" = 0 ]; then
    ROOT=self
  elif command -v su >/dev/null 2>&1 && _root_probe "su -c"; then
    ROOT=su
  elif command -v sudo >/dev/null 2>&1 && _root_probe "sudo -n"; then
    ROOT=sudo
  elif command -v rish >/dev/null 2>&1 && _probe_rish; then
    ROOT=rish
  else
    ROOT=none
  fi
}

_root_probe() {   # never hang forever waiting for a prompt nobody sees
  if command -v timeout >/dev/null 2>&1; then
    timeout 15 $1 true >/dev/null 2>&1
  else
    $1 true >/dev/null 2>&1
  fi
}

# `rish -c` exits 0 whatever happens, including when Shizuku is not running, so the probe
# needs a real answer: the shell uid it reports.
_probe_rish() {
  _rish_f=${TMPDIR:-/tmp}/.rish-probe-$$
  if command -v timeout >/dev/null 2>&1; then
    timeout 15 rish -c 'id -u' >"$_rish_f" 2>&1 || true
  else
    rish -c 'id -u' >"$_rish_f" 2>&1 || true
  fi
  _rish_ok=$(grep -qxE '0|2000' "$_rish_f" && echo yes)
  rm -f "$_rish_f"
  [ "$_rish_ok" = yes ]
}

# rish runs each command of a `;` chain separately and only the first one writes to the pipe:
# the rest leaks to the terminal. Redirecting on the caller side keeps every line, so anything
# that parses output (`stat`, `pm install`) goes through this instead of a bare pipe.
asroot_capture() {
  _cap_f=${TMPDIR:-/tmp}/.asroot-$$
  asroot "$1" >"$_cap_f" 2>&1
  cat "$_cap_f"
  rm -f "$_cap_f"
}

have_root() { detect_root; [ "$ROOT" != none ]; }

real_root() {
  detect_root
  [ "$ROOT" = su ] || [ "$ROOT" = sudo ] || [ "$ROOT" = self ]
}

root_desc() {
  detect_root
  case $ROOT in
    su)   echo "su (Magisk/KernelSU)" ;;
    sudo) echo "sudo" ;;
    rish) echo "rish (Shizuku: shell-level, no app-private reads)" ;;
    self) echo "already root" ;;
    *)    echo "none - install needs one tap in the system installer" ;;
  esac
}

asroot() {   # asroot "<command string>"
  detect_root
  case $ROOT in
    su)   su -c "$1" ;;
    sudo) sudo -n sh -c "$1" ;;
    rish) rish -c "$1" ;;
    self) sh -c "$1" ;;
    *)    echo "asroot: no root: $1" >&2; return 1 ;;
  esac
}

asroot_global() {   # read app-private data: /data/data/<pkg>/files/...
  detect_root
  case $ROOT in
    su)
      if timeout 15 su --mount-master -c true >/dev/null 2>&1; then
        su --mount-master -c "$1"
      else
        su -c "$1"      # older su: same namespace, usually still readable on Android <= 13
      fi ;;
    sudo) sudo -n sh -c "$1" ;;
    rish) rish -c "$1" ;;   # shell uid only: /data/local/tmp reads fine, other apps' data only if debuggable
    self) sh -c "$1" ;;
    *)    echo "asroot_global: no root: $1" >&2; return 1 ;;
  esac
}
