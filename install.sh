#!/usr/bin/env sh
# Install the apk on this device and start it.
#   ./install.sh [apk] [--bg]   root: silent pm install + am start   no root: one tap
#   --bg: start it on the invisible background display instead of stealing the screen
#         (needs root; see references/virtual-display.md)
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
LIB="$HERE/lib"; [ -f "$LIB/common.sh" ] || LIB="$HERE/../lib"
. "$LIB/common.sh"
load_app_env "$HERE"

BG=0
APK=""
for a in "$@"; do
  case "$a" in
    --bg) BG=1 ;;
    *) APK=$a ;;
  esac
done
APK=$(readlink -f "${APK:-$HERE/${APK_NAME:-app.apk}}")
[ -f "$APK" ] || die "no apk: $APK (run ./build.sh first)"

# The no-root path, and the fallback whenever a silent install cannot work (no root, or
# Shizuku's shell cannot read the apk / `pm install` is refused). One tap, then the app is
# installed; everything that drives it afterwards is a separate question.
install_via_ui() {
  [ "$BG" = 1 ] && warn "--bg needs a real root (su/sudo), not Shizuku's shell; installing normally"
  # Without this the installer cannot read the content:// URI and reports a bogus
  # "problem parsing the package" even though the apk is perfectly valid.
  ensure_termux_open_access
  say "opening the system installer - tap Install, then start the app"
  termux-open "$APK"
  say "installed manually: $APP_PACKAGE"
  say "tip: launching, logs and screenshots need root or Shizuku's shell (see references/testing.md)"
  exit 0
}

if ! have_root; then
  install_via_ui
fi

# rish is uid 2000, so the virtual display cannot start from it (see references/virtual-display.md).
if [ "$BG" = 1 ] && ! real_root; then
  warn "--bg needs a real root (su/sudo): Shizuku's shell cannot create a virtual display"
  BG=0
fi

# A Shizuku shell is not a silent installer. `pm install` from it on this ROM alternates
# between Success, "INSTALL_FAILED_ABORTED: User rejected permissions" and a multi-minute
# hang - with or without -g, and wrapping it in `timeout` flips it to the failure - so the
# only honest path is one tap in the system installer. Retrying here just wasted minutes.
if ! real_root; then
  say "no real root (Shizuku shell): opening the system installer"
  install_via_ui
fi

# system_server is what opens the apk for `pm install` - it cannot read /data/data/com.termux,
# so the file has to be staged somewhere world-readable first.
STAGE="$ANDROID_STAGE_DIR/$APP_PACKAGE.apk"
# Two traps with Shizuku's rish: its shell (uid 2000) cannot read /data/data/com.termux, and
# `rish -c` exits 0 whatever happens. So stage through external storage (readable by both) and
# confirm by size instead of trusting the exit code.
stage_apk() {
  if [ "$ROOT" = rish ]; then
    STASH="/storage/emulated/0/Download/$APP_PACKAGE.apk"
    cp "$APK" "$STASH" 2>/dev/null || return 1
    asroot "cp '$STASH' '$STAGE' && chmod 644 '$STAGE'" >/dev/null 2>&1
  else
    asroot "cp '$APK' '$STAGE' && chmod 644 '$STAGE'" >/dev/null 2>&1
  fi
  [ "$(asroot_capture "stat -c %s '$STAGE'" | tr -dc 0-9)" = "$(wc -c <"$APK" | tr -dc 0-9)" ]
}
stage_apk || { warn "cannot stage $APK -> $STAGE; falling back to the system installer"; install_via_ui; }

# Real root: one bounded attempt, then the system installer. `timeout -k` is what makes a
# verifier dialog finite - pm ignores SIGTERM.
PM_WAIT=${PM_WAIT:-120}
pm_result=$(asroot_capture "timeout -k 5 $PM_WAIT pm install -r -g '$STAGE'")
case $pm_result in
  *Success*) say "installed silently: $APP_PACKAGE" ;;
  *)
    warn "pm install did not succeed: $(printf '%s' "$pm_result" | tr '\n' ' ' | cut -c1-140)"
    install_via_ui
    ;;
esac

asroot "am force-stop '$APP_PACKAGE'" >/dev/null 2>&1 || true

if [ "$BG" = 1 ]; then
  # The app runs on a virtual display nobody sees on the panel; the phone stays usable.
  [ -n "$(sh "$HERE/vd.sh" id 2>/dev/null)" ] || sh "$HERE/vd.sh" create
  sh "$HERE/vd.sh" launch "$ACTIVITY"
  say "installed + started on background display $(sh "$HERE/vd.sh" id): $ACTIVITY"
  say "watch it: ./screen.sh --vd   drive it: sh $HERE/vd.sh tap X Y"
  exit 0
fi

# Android 14+ refuses activity starts from a background shell: make the launcher the
# foreground task first, then start.
asroot "input keyevent KEYCODE_HOME" >/dev/null 2>&1 || true
sleep 1
asroot "am start -n '$ACTIVITY'" || die "am start failed: $ACTIVITY"
say "installed + started: $ACTIVITY"
