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

if ! have_root; then
  [ "$BG" = 1 ] && warn "--bg needs root; falling back to the normal install"
  # Without this the installer cannot read the content:// URI and reports a bogus
  # "problem parsing the package" even though the apk is perfectly valid.
  ensure_termux_open_access
  say "no root: opening the system installer - tap Install, then start the app"
  termux-open "$APK"
  say "installed manually: $APP_PACKAGE"
  say "tip: only root can drive/verify the app from a script (see references/testing.md)"
  exit 0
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
  [ "$(asroot "stat -c %s '$STAGE'" 2>/dev/null | tr -dc 0-9)" = "$(wc -c <"$APK" | tr -dc 0-9)" ]
}
stage_apk || die "cannot stage $APK -> $STAGE"

# Guard against a verifier dialog that never returns (see silent-install.sh).
TMO=
if asroot "timeout 1 true" >/dev/null 2>&1; then TMO="timeout 300 "; fi

pm_out() { asroot "${TMO}pm install -r -g '$STAGE'" 2>&1; }
if ! pm_out | grep -q Success; then
  # OEM package verifiers (Play Protect on One UI, etc.) turn pm install into a dialog that
  # blocks forever, even as root. Turn verification off and retry once.
  warn "install failed - disabling the package verifier and retrying"
  sh "$HERE/silent-install.sh" >/dev/null 2>&1 || true
  pm_out | grep -q Success || die "install failed: $STAGE"
fi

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
