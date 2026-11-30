#!/bin/sh
# 一次性探针：我的页齿轮 → 设置弹层这条链，以及设置弹层里搬进来的三组。
#   sh .test/probe_mine3.sh
# 机制同 tools/shots_vue.sh：.devmode + jseval 钩子 + 后台显示。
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
  var L=function(m){console.log("PROBE3 "+m)};
  var A=__enote.actions, S=function(k){return __enote.state[k]};
  var sleep=function(ms){return new Promise(function(r){setTimeout(r,ms)})};
  var q=function(s){return [].slice.call(document.querySelectorAll(s))};
  var txt=function(el){return (el?el.textContent:"").replace(/\s+/g," ")};
  try{
    A.closeSheet();
    __enote.state.tab = "mine";
    await A.statsNow();
    await sleep(700);
    L("tab="+S("tab"));
    L("mineLi="+q("#view .li").length+" details="+q("#view details").length);
    L("mineHeadings="+q("#view .mine-heading").map(function(x){return x.textContent}).join("|"));
    L("statCells="+q("#view .statgrid .stat").length);
    L("notesCardKv="+q("#view .card .kv").map(function(x){return x.children[0].textContent}).join("|"));
    var gear=document.querySelector("#view .hero-gear");
    L("gear="+(gear?1:0)+" aria="+(gear?gear.getAttribute("aria-label"):"-"));
    gear.click();
    var t=0; while(t<25 && !(document.getElementById("sheet")&&document.getElementById("sheet").classList.contains("on"))) { await sleep(200); t++ }
    L("opened="+(document.getElementById("sheet").classList.contains("on")?1:0)+" t="+t);
    var p=document.querySelector("#sheet .panel");
    L("sheetTitle="+txt(document.querySelector("#sheet .phead")).slice(0,20));
    L("pgroups="+q("#sheet .pgroup").map(function(x){return x.textContent}).join("|"));
    L("sheetLi="+q("#sheet .li").length);
    L("runCard="+q("#sheet .mine-status").length+" usage="+txt(q("#sheet .li").filter(function(x){return /本地数据占用/.test(x.textContent)})[0]));
    A.closeSheet();
    L("done=1");
  }catch(e){ L("ERR="+e.message); L("done=1") }
})()'
echo "$JS" | "$PY" -c 'import json,sys; print(json.dumps({"js": sys.stdin.read()}))' > "$TMPD/probe3.json"
asroot_global "sh '$JSEVAL' '$TMPD/probe3.json'"
sleep 4
asroot_global "logcat -d -s enote:V" | grep "PROBE3" | tail -16
asroot_global "rm -f '$DATA/enote/.devmode'"
