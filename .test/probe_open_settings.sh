#!/bin/sh
# 一次性：把设置弹层打开（供截图），机制同 shots_vue.sh。
set -eu
HERE=$(cd "$(dirname "$0")/.." && pwd)
LIB="$HERE/lib"; . "$LIB/common.sh"
load_app_env "$HERE"
PY=python3
TMPD=${TMPDIR:-/data/data/com.termux/files/usr/tmp}
DATA="/data/data/$APP_PACKAGE/files"
UI_APP=$(asroot_global "stat -c%U '/data/data/$APP_PACKAGE'" | tr -d '\r')
asroot_global "touch '$DATA/enote/.devmode'; chown '$UI_APP:$UI_APP' '$DATA/enote/.devmode'"
VDID=$(sh "$HERE/vd.sh" id)
cat > "$TMPD/jseval_p.sh" <<EOS
#!/bin/sh
am start --display $VDID -n $ACTIVITY --es hook jseval --es arg "\$(cat "\$1")" >/dev/null
EOS
echo '{"js":"(function(){__enote.state.tab=\"mine\";__enote.actions.statsNow();setTimeout(function(){__enote.actions.settingsSheet();console.log(\"OPENSET done=1\")},400)})()"}' > "$TMPD/open.json"
asroot_global "sh '$TMPD/jseval_p.sh' '$TMPD/open.json'"
sleep 3
asroot_global "rm -f '$DATA/enote/.devmode'"
