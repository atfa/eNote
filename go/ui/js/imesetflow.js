// go/ui/js/imesetflow.js — 输入法子模块（原 lazytype）在笔记设置面板里的开关簇。
//
// 循环依赖安全（契约同 js/remindflow.js 文件头）：本模块顶层只声明函数，不读 app.js 的
// 任何东西；toast / dialog / settingsRefresh / subSheetVue 全部只在函数体里读。
//
// 状态语义（全部从 Android 桥现读，不另存一份到 settings.json——系统的
// enabled_input_methods / default_input_method 才是事实，存了就会漂）：
//   imeOn()      系统启用列表里有没有自家键盘（开关的状态源）
//   imeSelected() 当前默认键盘是不是自家（二级页的状态行）
// 桥本身是「拉」式接口，开 / 关之后立刻 settingsRefresh() 重读一次，和常驻后台
// （remindflow.js 的 applyKeepAlive）同一套时序。
import { toast } from './netflow.js'
import { dialog } from './app.js'
import { settingsRefresh } from './settingsflow.js'
import { subSheetVue } from './sheetflow.js'

function imeOn(){
  try { return !!(window.Android && Android.imeOn && Android.imeOn()) } catch(_){ return false }
}
function imeSelected(){
  try { return !!(window.Android && Android.imeSelected && Android.imeSelected()) } catch(_){ return false }
}
/* 设置 → 输入法：二级弹层（与运行日志 / AI 调用记录同一层，设置页不拆不重建）。 */
function imeSheet(){
  return subSheetVue('ime');
}
/* 关闭要二次确认：一关，别的 app 里就再也打不出这个键盘（要重新开启才能找回）。 */
function toggleIme(){
  if(!window.Android || !Android.setIme){ toast('输入法开关只在 app 内可用'); return }
  var on = !imeOn();
  if(!on){
    dialog({title:'关闭输入法', body:'关闭后「懒得记」键盘从系统输入法列表里消失，要打 Chinese 得先在设置里重新开启。',
      ok:'关闭', danger:true, onOk:function(){ applyIme(false) }});
    return;
  }
  applyIme(true);
}
function applyIme(on){
  Android.setIme(on);
  settingsRefresh();
  toast(on ? (imeSelected() ? '已开启并设为默认键盘' : '已开启 · 在系统输入法选择器里可切换到它')
           : '已关闭输入法');
  setTimeout(function(){ settingsRefresh(); if(document.querySelector('#sheet.on')) { /* 二级页开着时重画由 refresh 驱动 */ } }, 500);
}
/* 只把自家键盘设为默认（二级页「已开启但不是默认」中间态的引导动作）。
   vivo 上写 secure settings 后当前焦点窗口往往不立刻换键盘，这个按钮就是
   给用户的那个显式一步；Java 侧写 DEFAULT_INPUT_METHOD，重读后状态行自己变。 */
function imeSetDefault(){
  if(!window.Android || !Android.imeSetDefault){ toast('设为默认只在 app 内可用'); return }
  Android.imeSetDefault();
  settingsRefresh();
  toast(imeSelected() ? '已设为默认键盘' : '系统没切过来 · 可点「打开键盘设置」或在输入框里手动选');
  setTimeout(settingsRefresh, 500);
}
/* 键盘自己的设置页（键位、词典、离线润色、无障碍回切都在里面），是独立的 Activity。 */
function openImePage(){
  if(!window.Android || !Android.openImePage){ toast('键盘设置只在 app 内可用'); return }
  Android.openImePage();
}

export { imeOn, imeSelected, imeSheet, toggleIme, applyIme, imeSetDefault, openImePage }
