// go/ui/js/addflow.js — 「记一笔」与「添加待办」那一簇从 app.js 搬出来（P14 S6 步骤 40）。
//
// 循环依赖安全（契约同 js/shotflow.js 文件头）：本模块顶层不读 app.js 的任何东西，
// 从 app.js 拿的（toast / api / refresh / syncBox / SHEETARGB）全部只在函数体里读。
// 原来那行 `var SHEETARG = SHEETARGB.v` 删掉了两个问题：它在求值期读 app.js 的盒子
// （模块求值顺序是 import 先跑，那时 SHEETARGB 还是 undefined → 整份 app.js 抛
// TypeError、页面全白），而且 SHEETARG 只写不读，是个死变量。写 nid 直接 syncBox。
import { Vue } from './vue.js'
import { sheetVue, closeSheet, sheetVersion } from './sheetflow.js'
import { shell } from './shell.js'
import { refresh, syncBox, SHEETARGB } from './app.js'
import { api, apiTimeout, toast } from './netflow.js'
import { STT, voiceStop, voiceClear } from './voiceflow.js'
import { shotTaskDone } from './shotflow.js'
/* 记一笔的手输文字与语音草稿一起保留到提交成功。添加待办每次打开使用默认值。 */
var FORMS = Vue.reactive({ v: { add: null, todo: null } });
const DRAFTMEDIA = Vue.reactive({ files: [], picking: false });
let mediaRequest = '';
let pendingDraft = null;

function draftID(){
  const random = crypto.getRandomValues(new Uint8Array(16));
  return 'draft-' + Array.from(random, n => n.toString(16).padStart(2, '0')).join('');
}

function formSet(name, k, v){ var f = FORMS.v[name]; if(f) f[k] = v }
function addSheet(){
  if (!FORMS.v.add) FORMS.v.add = { text: '' };
  /* kind='add' 是 CSS 钩子：面板改成 flex 列，内容滚动、提交按钮固定在底栏
     （见 css/views/voice.css 的 .panel[data-kind="add"]）。 */
  return sheetVue('add', false, 'add');
}
function draftHasContent(){
  return Boolean((FORMS.v.add?.text || '').trim() || STT.v.segs.length || DRAFTMEDIA.files.length);
}

/* 整理结果占用首段语音的文字位。图片、附件、语音原件和手输文字一次入队。 */
async function addNote(){
  if (STT.v.busy || STT.v.organizing || DRAFTMEDIA.picking) return;
  if (STT.v.organizedStale) { toast('语音已变化，请重新整理或使用原文'); return }
  if (STT.v.organized !== null && !STT.v.organized.trim()) {
    toast('整理后的文字为空，请编辑或使用原文'); return;
  }
  const openedSheet = sheetVersion();
  STT.v.busy = true;
  try {
    if (STT.v.listening || STT.v.settling) await voiceStop();
    if (STT.v.organizedStale) { toast('语音已变化，请重新整理或使用原文'); return }
    if (!draftHasContent()) { toast('按住说话'); return }
    const organized = STT.v.organized;
    const body = {
      text: (FORMS.v.add?.text || '').trim(),
      audios: STT.v.segs.map((s, i) => ({
        text: organized === null ? s.text : (i === 0 ? organized : ''),
        path: s.path || '', name: s.name || ''
      })),
      files: DRAFTMEDIA.files.slice()
    };
    const signature = JSON.stringify(body);
    if (pendingDraft?.signature !== signature) pendingDraft = { signature, id: draftID() };
    const result = await apiTimeout('/api/draft', { id: pendingDraft.id, ...body });
    if (!result?.ok) { toast(result?.error || '发送失败，请重试'); return }
    pendingDraft = null;
    voiceClear();
    FORMS.v.add.text = '';
    DRAFTMEDIA.files = [];
    if (shell.sheet.on && sheetVersion() === openedSheet) closeSheet();
    toast('已记录');
    refresh();
  } catch {
    toast('未收到发送结果，可以重试');
  } finally {
    STT.v.busy = false;
  }
}

function pickDraftImage(){ pickDraftMedia(true) }
function pickDraftFile(){ pickDraftMedia(false) }
function pickDraftMedia(imageOnly){
  if (DRAFTMEDIA.picking || STT.v.busy || STT.v.listening) return;
  if (!window.Android?.pickDraftMedia) { toast('请在 Android 应用里选择附件'); return }
  mediaRequest = draftID();
  DRAFTMEDIA.picking = true;
  /* 横幅不在开选择器时就挂：那时还没有任何 OCR，挂上去只会闪一下。
     Java 侧逐张 OCR 的 draftOcrProgress 会把它点起来。 */
  try {
    window.Android.pickDraftMedia(mediaRequest, imageOnly);
  } catch {
    mediaRequest = '';
    DRAFTMEDIA.picking = false;
    shotTaskDone();
    toast('无法打开文件选择器');
  }
}

function discardDraftFile(path){
  if (path) api('/api/draft/discard', { path }).catch(() => {});
}

function removeDraftFile(path){
  if (STT.v.busy) return;
  const i = DRAFTMEDIA.files.findIndex(file => file.path === path);
  if (i === -1) return;
  DRAFTMEDIA.files.splice(i, 1);
  discardDraftFile(path);
}

/* 一次选择 / 一次分享得到的都是 {files:[...]}；老的 {file:{...}} 继续认，别把旧 APK 的回调打断。 */
function draftFilesFrom(result){
  if (Array.isArray(result?.files)) return result.files.filter(f => f && f.path && f.name);
  if (result?.file?.path && result.file.name) return [result.file];
  return [];
}

function addDraftFiles(files){
  const seen = new Set(DRAFTMEDIA.files.map(f => f.path));
  let added = 0;
  for (const file of files) {
    if (seen.has(file.path)) continue;
    seen.add(file.path);
    DRAFTMEDIA.files.push(file);
    added++;
  }
  return added;
}

window.onDraftMedia = (request, result) => {
  const incoming = draftFilesFrom(result);
  if (request !== mediaRequest) {
    /* 过期回调：只清理自己 stage 出来但没人收的副本，别动当前草稿。 */
    if (!request || !request.startsWith('share-')) {
      const live = new Set(DRAFTMEDIA.files.map(f => f.path));
      incoming.forEach(f => { if (!live.has(f.path)) discardDraftFile(f.path) });
    }
    return;
  }
  mediaRequest = '';
  DRAFTMEDIA.picking = false;
  /* 选图回来时 OCR 已经在 Java 侧跑完了（stageDraftMedia 逐张回调 draftOcrProgress），
     这里只负责收尾：横幅收起，再报告结果。 */
  shotTaskDone();
  if (incoming.length) {
    const added = addDraftFiles(incoming);
    toast(result?.error || (added > 1 ? '已添加 ' + added + ' 个附件' : '已添加附件'));
  } else if (!result?.cancelled) toast(result?.error || '无法读取所选文件');
};

/* ShareActivity 的 ACTION_SEND_MULTIPLE 落点：文件已 stage 成 draft-*，这里收进草稿并打开面板。 */
window.onSharedDraftFiles = function(payload){
  const files = draftFilesFrom(payload);
  if (!files.length) { if (payload?.error) toast(payload.error); return }
  const text = String(payload?.text || '').trim();
  if (text) {
    if (!FORMS.v.add) FORMS.v.add = { text: '' };
    if (!FORMS.v.add.text) FORMS.v.add.text = text;
  }
  const added = addDraftFiles(files);
  if (!shell.sheet.on || shell.sheet.kind !== 'add') addSheet();
  toast(payload?.error || (added > 1 ? '已收进 ' + added + ' 个附件，可在「记一笔」里确认' : '已收进草稿，可在「记一笔」里确认'));
};
/* 给哪条笔记加待办：弹层组件不接 props（mountSheet 只挂不传），所以存进模块变量，
   组件挂载时读一次（见 views/sheets.js 的 AddTodoSheetView）。 */
function addTodoSheet(nid){
  syncBox(SHEETARGB, nid);
  FORMS.v.todo = { text:'', date:'', time:'', pri:'normal' };
  return sheetVue('addtodo');
}
async function addTodo(nid){
  var f = FORMS.v.todo || {};
  var t = String(f.text || '').trim(); if(!t){toast('写点内容吧');return;}
  var due = f.date ? f.date+'T'+(f.time||'09:00') : '';
  var r = await api('/api/todo',{action:'add',noteId:nid,text:t,due:due,priority:f.pri||'normal'});
  closeSheet(); toast(r.ok?'已添加':'失败'); refresh();
}
/* app.js 把 addSheet 挂在 fab（FABS 的 fn）、把 addTodoSheet / formSet / FORMS / sheetArg
   挂进 HOST（sheet:add / sheet:addtodo / view:notes 的「待办」按钮）；SHEETARGB 这个盒子
   留在 app.js 的盒子区（声明顺序是硬要求），那边 HOST 的 getter 读 SHEETARGB.v。 */
export { FORMS, DRAFTMEDIA, formSet, addSheet, addNote, draftHasContent, pickDraftImage,
  pickDraftFile, removeDraftFile, addTodoSheet, addTodo }
