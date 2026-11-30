#!/bin/sh
# 一次性探针：量「我的」页 hero 的副标题有没有溢出、齿轮位置对不对。
#   sh .test/probe_mine2.sh
# 机制同 tools/shots_vue.sh：.devmode + jseval 钩子 + 后台显示截图。
set -eu
HERE=$(cd "$(dirname "$0")/.." && pwd)
LIB="$HERE/lib"; [ -f "$LIB/common.sh" ] || LIB="$HERE/../lib"
. "$LIB/common.sh"
load_app_env "$HERE"
PY=python3
TMPD=${TMPDIR:-/data/data/com.termux/files/usr/tmp}
DATA="/data/data/$APP_PACKAGE/files"
UI_APP=$(asroot_global "stat -c%U '/data/data/$APP_PACKAGE'" | tr -d '\r')
asroot_global "touch '$DATA/enote/.devmode'; chown '$UI_APP:$UI_APP' '$DATA/enote/.devmode'"
VDID=$(sh "$HERE/vd.sh" id)
JSEVAL="$TMPD/probe_jseval.sh"
cat > "$JSEVAL" <<EOS
#!/bin/sh
am start --display $VDID -n $ACTIVITY --es hook jseval --es arg "\$(cat "\$1")" >/dev/null
EOS
JS='(async function(){
  var L=function(m){console.log("PROBE2 "+m)};
  var A=__enote.actions, S=function(k){return __enote.state[k]};
  var sleep=function(ms){return new Promise(function(r){setTimeout(r,ms)})};
  var r=function(el){ var b=el.getBoundingClientRect(); return {x:Math.round(b.x),y:Math.round(b.y),w:Math.round(b.width),h:Math.round(b.height)} };
  try{
    __enote.state.tab="mine";
    await A.statsNow();
    await sleep(600);
    var hero=document.querySelector("#view .hero");
    var p=document.querySelector("#view .hero p");
    var gear=document.querySelector("#view .hero-gear");
    var grid=document.querySelector("#view .statgrid");
    L("vw="+window.innerWidth);
    L("hero="+JSON.stringify(r(hero)));
    L("p="+JSON.stringify(r(p))+" lines="+Math.round(p.getBoundingClientRect().height/parseFloat(getComputedStyle(p).lineHeight))+" text="+p.textContent);
    L("gear="+JSON.stringify(r(gear)));
    L("grid="+JSON.stringify(r(grid))+" cells="+grid.children.length);
    L("headings="+[].slice.call(document.querySelectorAll("#view .mine-heading")).map(function(x){return x.textContent}).join("|"));
    L("details="+document.querySelectorAll("#view details").length);
    L("li="+document.querySelectorAll("#view .li").length);
    L("done=1");
  }catch(e){ L("ERR="+e.message); L("done=1") }
})()'
echo "$JS" | "$PY" -c 'import json,sys; print(json.dumps({"js": sys.stdin.read()}))' > "$TMPD/probe2.json"
asroot_global "sh '$JSEVAL' '$TMPD/probe2.json'"
sleep 3
asroot_global "logcat -d -s enote:V" | grep "PROBE2" | tail -14
asroot_global "rm -f '$DATA/enote/.devmode'"
