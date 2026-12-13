// go/ui/js/settingsflow.js — 设置页 / 排序偏好那一簇从 app.js 搬出来（P14 S6 步骤 32）。
//
// 循环依赖安全（契约同 js/shotflow.js 文件头）：本模块先被求值，顶层只碰 vue.js 的 Vue 与
// 自己新建的 reactive 盒子；app.js 那边（S / tab / prefs / P / savePrefs / searchNow / setQ /
// pageSheetVue / sheetPaint / shell / ST / statsNow …）全部只在函数体里读。
// `q` 是只读绑定，resetPrefs 要清它，走 app.js 的 setQ()（同 SRK 装盒那条教训）。
import { Vue, sheetPaint } from './vue.js'
import { shell } from './shell.js'
import { subSheetVue } from './sheetflow.js'
import { S, tab, prefs, P, savePrefs, searchNow, setQ, closeSheet, askDel, refresh, ST, statsNow, pageSheetVue, render, hbKick } from './app.js'
import { $ } from './domutil.js'
import { api, toast } from './netflow.js'

/* 步骤 20：设置页六个输入框的值搬进状态（SFORM）。以前 saveSettings() 是
   `$('#sUrl').value.trim()` —— DOM 是用户输入的真相源，Vue 那一侧看不见正在打的东西，
   夹具要改一个字段只能写 DOM，settingsRefresh() 还得专门写注释警告「重建会把正在打的
   字清掉」。现在输入写进 SFORM，DOM 是它的纯函数：重绘不再丢字，探针能读能写。
   打开设置页时从 S.settings 灌初值；保存成功后用服务端回包重灌（服务端会规范化）。 */
var SFORM = Vue.reactive({ v: null });
function formFill(){
  var s = S.settings || {};
  SFORM.v = { baseUrl: s.baseUrl || '', apiKey: s.apiKey || '', model: s.model || '',
    timeoutS: s.timeoutS || 90, maxTokens: s.maxTokens || 2048,
    temperature: s.temperature == null ? 0.2 : s.temperature };
}
function formInput(k, v){ if(SFORM.v) SFORM.v[k] = v }
function settingsSheet(){
  /* 步骤 11：只剩 Vue 一条路径（SettingsSheetView）。dataset.kind 是 CSS 钩子
     （css/views/settings.css 靠它定位设置页）；步骤 15 面板归 Vue 所有，钩子走状态。 */
  formFill();
  return pageSheetVue('settings', '设置', 'settings');
}
/* 只重绘设置页本身，并把滚动位置放回去（开关、权限回来后刷新用）*/
function settingsRefresh(){
  if(shell.sheet.kind !== 'settings' || !shell.sheet.on) return;
  var el = $('#panel');
  var top = el ? el.scrollTop : 0;
  /* 不重建 DOM：computed 全依赖 tick，sheetPaint() bump 一次就整页重算。
     步骤 20 起输入框的值在 SFORM 里，重建也不会丢正在打的字了；这里依旧只重画不重建，
     因为重建会打断输入法的组合中状态（Android 上拼音打一半被吞）。 */
  sheetPaint();
  requestAnimationFrame(function(){ if(el) el.scrollTop = top });
}
function backupSheet(mode, title){
  const back = shell.sheet.on && shell.sheet.kind === 'settings' ? settingsSheet : null;
  return pageSheetVue('backup', title, mode, back);
}
function exportJSON(){ return backupSheet('backup-export', '导出 JSON') }
function importJSON(){ return backupSheet('backup-import', '导入 JSON') }

async function refreshAfterRestore(){
  ST.v = null;
  await refresh();
  statsNow();
}
window.enoteRefreshAfterRestore = refreshAfterRestore;
function clearAllNotes(){
  var n = ST.v ? ST.v.notes.total : (S.info.notes||0);
  askDel('清空全部 '+n+' 条笔记？附件文件一并删除，设置与 API Key 保留。', function(){
    api('/api/clear', {}).then(function(r){
      toast(r.ok ? ('已删除 '+r.deleted+' 条') : ('清空失败: '+(r.error||'')));
      ST.v = null; refresh(); statsNow();
    }, function(e){ toast('清空失败: '+e) });
  });
}
/* ---------- 排序 / 筛选浮层（R3，P3 接服务端）----------
   步骤 16c：组由当前 tab 决定这件事进了 views/sheets.js 的 SortSheetView（那里逐字
   比对过迁移前的字符串），本文件只留「开哪个弹层」。setPref / resetPrefs 的副作用
   （写 prefs → 关弹层 → searchNow → savePrefs）没动：test.sh 的排序页用例直接点那些按钮。 */
function sortSheet(){
  return pageSheetVue('sort', '排序与筛选');
}
function aboutSheet(){
  return subSheetVue('about');
}
/* 设置页「语音模型」导入：系统选择器挑目录 → Java 校验 SHA → 存路径（指路式）。
   轮询的耐心全交给 Java 的状态机：只有 done/failed/cancelled 才结束。 */
var VOICEIMP = Vue.reactive({ busy: false, error: '' });
async function importVoiceModel(){
  if (VOICEIMP.busy) return;
  VOICEIMP.busy = true; VOICEIMP.error = '';
  try {
    if (!window.Android?.pickVoiceModelFolder || !window.Android?.voiceModelImportState) {
      throw new Error('请在 eNote Android 应用里选择模型目录');
    }
    window.Android.pickVoiceModelFolder();
    let st = null;
    for (;;) {
      st = JSON.parse(window.Android.voiceModelImportState());
      if (st.state === 'done' || st.state === 'failed' || st.state === 'cancelled') break;
      if (st.state !== 'picking' && st.state !== 'copying') throw new Error('未能启动导入，请重试');
      await new Promise(r => setTimeout(r, 400));
    }
    if (st.state === 'failed') VOICEIMP.error = st.error || '导入失败';
    if (st.state === 'done') { toast('语音模型导入完成'); refresh(true); }
  } catch(e){ VOICEIMP.error = e.message }
  finally { VOICEIMP.busy = false }
}

/* 四模块重排（2026-12-12）：设置首页只是入口列表，四个模块各开一个第二层弹层
   （subSheetVue 不动主层，关掉即回首页）；功能页下的笔记子模块同样走 subSheetVue，
   第三层顶替第二层，关闭后回设置首页。 */
function aiSheet(){ return subSheetVue('ai') }
function featNoteSheet(){ return subSheetVue('featnote') }
/* 键盘设置（新）：逐项重建的入口，旧的原生页仍由 openImePage 打开。
   每一项迁完并验收后才接上真正的设置界面；在那之前点开只说明状态，不改动任何设置。 */
function keyboardSheet(){ return subSheetVue('keyboard') }
/* 权限（一级入口）：一页三组，不设二级页面。 */
function permissionsSheet(){ return subSheetVue('permissions') }
var KEYBOARD_SECTION_NAMES = {
  system: '键盘与系统', panel: '悬浮面板', feedback: '按键反馈',
  look: '键盘外观与分栏', row0: '自定义键盘控制键', symbols: '自定义字母键符号',
  repair: '拼音纠错', dictionary: '个人词典',
  polish: '离线润色', return: '回切与自动恢复'
};
/* 已迁移的项在这里登记；没登记的仍然提示「还没迁移」。 */
var KEYBOARD_MIGRATED = {
  system: 'keyboardSystem', panel: 'keyboardPanel',
  feedback: 'keyboardFeedback', repair: 'keyboardRepair',
  polish: 'keyboardPolish',
  row0: 'keyboardRow0', symbols: 'keyboardSymbols',
  dictionary: 'keyboardDictionary', return: 'keyboardReturn'
};
/* 键盘外观与分栏留在原生页：那一页的预览是用 KeyboardPreview 按真实布局绘制的，
   搬进 WebView 只能画近似示意。它已经满足「底部常驻预览 + 改动实时可见」，不再重写。
   这里直接调桥而不复用 app.js 的 openImePage：那个函数没进 app.js 的导出表，
   从本模块引用会拿到 undefined，点击静默失败。 */
function openKeyboardLookPage(){
  if (!(window.Android && Android.openKeyboardLookPage)) { toast('键盘设置只在 app 内可用'); return }
  Android.openKeyboardLookPage();
}

function keyboardSection(key){
  if (key === 'look') { openKeyboardLookPage(); return; }
  var sheet = KEYBOARD_MIGRATED[key];
  if (sheet) return subSheetVue(sheet);
  var name = KEYBOARD_SECTION_NAMES[key] || '这一项';
  toast(name + '还没迁移。迁移完成前请用「打开旧的键盘设置页」。');
}
function setPref(k, v){ P()[k] = v; closeSheet(); searchNow(); savePrefs(); }
function resetPrefs(){
  prefs[tab] = tab==='todos' ? {sort:'due',done:'open',pri:'all'}
             : tab==='files' ? {sort:'new',kind:'all'} : {sort:'new',src:'all',status:'all',file:'all'};
  setQ('');
  closeSheet(); searchNow(); savePrefs();
}

async function saveSettings(){
  /* 步骤 20：六项全部来自 SFORM（输入框是它的纯函数），不再 $('#sUrl').value 读 DOM。
     useAI 是开关，直接读 S.settings（van-switch 的那条线，见 18e）。 */
  var f = SFORM.v || {};
  var s = {baseUrl:String(f.baseUrl||'').trim(), apiKey:String(f.apiKey||'').trim(),
    model:String(f.model||'').trim(), timeoutS:parseInt(f.timeoutS)||90,
    maxTokens:parseInt(f.maxTokens)||2048, useAI:S.settings.useAI,
    temperature:f.temperature===''?0.2:parseFloat(f.temperature)||0.2};
  var r = await api('/api/settings', s);
  toast(r.ok?'已保存':'保存失败');
  if(r.ok){ S.settings=r.settings; formFill(); render(); }
}
/* 设置页「下载 / 重试」：让 Java 去下（或重下）SenseVoice 模型。进度从 Java 经 Go 的
   /api/state 回流到设置卡，这里只负责触发；重复点安全（Java 侧有闩）。
   hbKick() 不可省：Java 发布新状态是异步的，不主动开快轮询窗口，UI 要等到下一次
   30s 心跳才动（真机：点了没反应，用户以为坏了又点一次）。 */
function sttDownload(){
  if(window.Android && window.Android.sttDownload) window.Android.sttDownload();
  hbKick();
  refresh(true);
}
/* 设置页「删除并重下」：让 Java 删掉 239 MB 模型再重下（录音中会被拒）。
   进度同样从 Java 经 /api/state 回流，这里只负责触发。 */
function sttRedownload(){
  if(window.Android && window.Android.sttRedownload) window.Android.sttRedownload();
  hbKick();
  refresh(true);
}
/* 设置页进度条旁的「停止」：中断下载，.part 留着，下次点下载续传。 */
function sttCancel(){
  if(window.Android && window.Android.sttCancel) window.Android.sttCancel();
  hbKick();
  refresh(true);
}
/* 步骤 32：app.js 把下面这些名字挂进 HOST / HOST_KEYS / window.__enoteActions，
   views/settings.js 与 views/sheets.js 通过 H.xxx 读它们。 */
export { SFORM, formFill, formInput, settingsSheet, settingsRefresh, exportJSON, importJSON,
  clearAllNotes, sortSheet, setPref, resetPrefs, saveSettings, refreshAfterRestore, aboutSheet,
  aiSheet, featNoteSheet, keyboardSheet, keyboardSection, permissionsSheet, VOICEIMP, importVoiceModel,
  sttDownload, sttRedownload, sttCancel }
