#!/bin/sh
# 只重生成「我的页 / 设置页」那四张视觉记录（tools/shots_vue.sh 的步骤 10）。
# 整套 shots_vue.sh 要跑剪贴板 / 分享夹具，改我的页时等不起；这四张的夹具是纯 JS 注入，
# 单独跑就够。机制与 shots_vue.sh 逐字一致（jseval 钩子 + 后台显示截图）。
#   sh .test/shots_mine10.sh
set -eu
HERE=$(cd "$(dirname "$0")/.." && pwd)
LIB="$HERE/lib"; [ -f "$LIB/common.sh" ] || LIB="$HERE/../lib"
. "$LIB/common.sh"
load_app_env "$HERE"
PY=python3
have_root || die "需要 root 才能 am start 和截图"
OUT="$HERE/docs/shots"
TMPD=${TMPDIR:-/data/data/com.termux/files/usr/tmp}
DATA="/data/data/$APP_PACKAGE/files"
UI_APP=$(asroot_global "stat -c%U '/data/data/$APP_PACKAGE'" | tr -d '\r')
[ -n "$UI_APP" ] || die "读不到 app 属主，无法开 .devmode"
asroot_global "touch '$DATA/enote/.devmode'; chown '$UI_APP:$UI_APP' '$DATA/enote/.devmode'"
JSEVAL="$TMPD/shots_jseval.sh"
shoot() {
  name="$1"; extra="${2:-}"
  js="(async function(){ var sleep=function(ms){return new Promise(function(r){setTimeout(r,ms)})}; __enote.state.tab='notes'; await render(); ${extra} await sleep(700); console.log('SHOT $name ok=1') })()"
  f="$TMPD/vshot_$name.json"
  "$PY" -c 'import json,sys; print(json.dumps({"js": sys.argv[1]}))' "$js" > "$f"
  asroot_global "sh '$JSEVAL' '$f'"
  sleep "${SHOT_WAIT:-1.5}"
  sh "$HERE/vd.sh" shot "$OUT/$name.png" >/dev/null
  say "  → docs/shots/$name.png"
}
# 启动配方拄 test.sh --vd 的开头（逐字踩出来的）：虚拟屏只在手机醒着时才是 ON，
# 屏一灭它就 OFF（截图全白）；而 Vivo 上 SafeActivityOptions 会拒「在虚拟屏上起新任务」，
# 只有当 app 已在那块屏上时 am start --display 才是投递给现有实例——所以先重建屏再起。
asroot_global "input keyevent 224" >/dev/null 2>&1 || true
asroot_global "wm dismiss-keyguard" >/dev/null 2>&1 || true
asroot_global "echo enote_shots > /sys/power/wake_lock" >/dev/null 2>&1 || true
asroot_global "am force-stop $APP_PACKAGE" >/dev/null
sh "$HERE/vd.sh" destroy >/dev/null 2>&1 || true
sh "$HERE/vd.sh" create >/dev/null || die "vd.sh create failed"
VDID=$(sh "$HERE/vd.sh" id)
[ -n "$VDID" ] || die "没有后台显示"
say "后台显示：$VDID"
asroot_global "am start --display $VDID -n $ACTIVITY" >/dev/null
sleep 6
sh "$HERE/vd.sh" power 2 >/dev/null 2>&1 || true
sleep 1
onvd=$(asroot_global "dumpsys window | grep -c 'mCurrentFocus=Window{.*$APP_PACKAGE'" | tr -d '\r')
say "app 在后台显示上：$onvd"
# jseval 包装必须在这里写：display id 会随 destroy/create 换号，提前写死的 id
# 到注入时已经不存在（am start 报 SecurityException: ... launchDisplayId=N）。
cat > "$JSEVAL" <<EOS
#!/bin/sh
am start --display $VDID -n $ACTIVITY --es hook jseval --es arg "\$(cat "\$1")" >/dev/null
EOS

# ---------- 步骤 10：我的页（tab）/ 设置页（弹层）----------
# P19 之后我的页只有统计：六格 + 近 7 天 + 笔记状态（含本地数据占用）+ 常见标签，
# 设置入口是 hero 右上角的齿轮；截图捕获 / 备份与数据 / 运行与诊断都在设置弹层里，
# 所以 vue-settings 那两张现在要能拍到这三组（面板变长了，滚动条归 .panel 自己管）。
STFIX="__enote.state.ST={notes:{total:3,done:1,raw:1,error:1,queued:1,parsing:0},"
STFIX="$STFIX todos:{total:2,open:1,overdue:1},attach:{count:4,missing:1},bytes:1572864,"
STFIX="$STFIX ai:{calls:12,ok:11,fail:1,avgMs:2300,model:'fixture-model',url:'https://fixture.test/v1',lastAt:'2026-11-24T01:00',lastMs:1200},"
STFIX="$STFIX days:[{day:'2026-11-18',label:'11-18',notes:0,todos:0,done:0},{day:'2026-11-19',label:'11-19',notes:1,todos:0,done:1},{day:'2026-11-20',label:'11-20',notes:0,todos:2,done:0},{day:'2026-11-21',label:'11-21',notes:2,todos:1,done:1},{day:'2026-11-22',label:'11-22',notes:0,todos:0,done:0},{day:'2026-11-23',label:'昨天',notes:3,todos:2,done:2},{day:'2026-11-24',label:'今天',notes:3,todos:1,done:1}],"
STFIX="$STFIX tags:[{tag:'工作',n:3},{tag:'阅读',n:1}]};"
SHOT_WAIT=3
settheme() {
  "$PY" -c 'import json,sys; print(json.dumps({"js":"setTheme(\""+sys.argv[1]+"\")"}))' "$1" > "$TMPDIR/vtheme.json"
  asroot_global "sh '$JSEVAL' '$TMPDIR/vtheme.json'"
  sleep 2.5
}
CLEAN="shotOverlay(false); closeSheet();"
TOAST="await sleep(500); var _t=document.getElementById('toast'); if(_t) _t.className='';"
MINEON="Array.prototype.forEach.call(document.querySelectorAll('.tabbar .tab'), function(b){ b.className='tab'+(b.dataset.tab==='mine'?' on':'') });"
SHEETON="var _sh=document.getElementById('sheet'); _sh.className='sheet'; void _sh.offsetWidth; _sh.className='sheet on';"
settheme light
shoot vue-stats-light "${CLEAN} __enote.state.tab='mine'; ${MINEON} ${STFIX} await render(); ${TOAST}"
settheme dark
shoot vue-stats-dark "${CLEAN} __enote.state.tab='mine'; ${MINEON} ${STFIX} await render(); ${TOAST}"
settheme light
shoot vue-settings-light "${CLEAN} __enote.state.tab='mine'; ${MINEON} await render(); settingsSheet(); ${SHEETON} ${TOAST}"
settheme dark
shoot vue-settings-dark "${CLEAN} __enote.state.tab='mine'; ${MINEON} await render(); settingsSheet(); ${SHEETON} ${TOAST}"
asroot_global "am start --display $VDID -n $ACTIVITY --es hook jseval --es arg '{\"js\":\"(async function(){ shotOverlay(false); closeSheet(); setTheme(\\\"light\\\"); console.log(\\\"SHOT cleanup ok=1\\\") })()\"}'" >/dev/null
asroot_global "rm -f '$DATA/enote/.devmode'"
c=$(md5sum "$OUT"/vue-stats-*.png "$OUT"/vue-settings-*.png 2>/dev/null | awk '{print $1}' | sort -u | wc -l)
say "图片唯一数：$c / 4"
[ "$c" -ge 4 ] || die "截图重复/缺失：我的页/设置页注入没生效（ST 夹具或 settingsSheet 没跑）"
