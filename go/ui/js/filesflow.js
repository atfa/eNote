// go/ui/js/filesflow.js — 附件页（R4）从 app.js 搬出来（P14 S6 步骤 31）。
//
// 循环依赖安全（契约同 js/shotflow.js 文件头）：本模块先被求值，顶层只碰 vue.js 的 Vue 与
// 自己新建的 reactive 盒子；app.js 那边（api / apiTimeout / P / q / SRK / reassign /
// paintStatus / errText / render / enterCls / toast / askDel / refresh）全部只在函数体里读。
// `q` 与 `tab` 一样是会被重新赋值的 var，靠 ES module 的活绑定传过来。
import { Vue } from './vue.js'
import { NOTE_DETAIL } from './statebox.js'
import { S, P, q, SRK, reassign, paintStatus, render, enterCls, askDel, refresh } from './app.js'
import { api, apiTimeout, errText, toast } from './netflow.js'
import { subSheetVue } from './sheetflow.js'

const attachmentPreview = Vue.shallowRef(null)

/* ---------- 附件页（R4）----------
   数据来自 /api/attachments（服务端过滤/排序，含磁盘文件数校验）。 */
var FA = Vue.reactive({items:[], total:0, bytes:0, files:0, missing:0, scanned:0, diskFiles:0, loaded:false, error:''});
/* 步骤 13：附件页的抢占判定以前用**服务端搜索共用的** searchSeq，笔记页搜索一在飞，
   附件页这次请求的结果就被整次丢掉（`if(my !== searchSeq) return`），FA.loaded 永远停在
   false → 用户侧症状是附件页停在骨架屏，只能切走再切回来。真机套件也撞过（步骤 11 的
   「跑一次红一次绿」，当时只在测试侧轮询盖住）。现在：
   ① 用附件页自己的 filesSeq，只有更新的 filesNow 能抢占它；
   ② 请求有超时（apiTimeout），卡死的 fetch 不会把这一页永久钉在骨架屏；
   ③ 失败记 FA.error 并自动退避重试（最多 2 次），骨架屏上同时给「重试」按钮。 */
var filesSeq = 0, filesRetry = 0;
var KIND = {image:'image',pdf:'file-pdf',doc:'file',sheet:'file-sheet',slides:'file-slides',text:'file-text',audio:'music',video:'film',archive:'archive',file:'clipfile'};
/* 详情页附件格子：类型标签和字母徽标共用一份表，附件页与预览页也读它，避免各处一套文案。 */
var TYPE_LABEL = {image:'图片', audio:'音频', video:'视频', pdf:'PDF', doc:'文档', sheet:'表格',
  slides:'演示文稿', text:'文本', archive:'压缩包', file:'文件'};
var TILE_META = {image:{icon:'image'}, audio:{icon:'music'}, video:{icon:'film'},
  pdf:{icon:'file-pdf', letter:'PDF'}, doc:{icon:'file', letter:'W'},
  sheet:{icon:'file-sheet', letter:'X'}, slides:{icon:'file-slides', letter:'P'},
  text:{icon:'file-text'}, archive:{icon:'archive', letter:'ZIP'}, file:{icon:'clipfile'}};
function attachmentTypeLabel(attachment){
  return TYPE_LABEL[attachmentKind(attachment)] || attachment.mime || '文件';
}
function attachmentTile(attachment){
  var kind = attachmentKind(attachment);
  var meta = TILE_META[kind] || TILE_META.file;
  var name = attachment.name || (kind === 'image' ? '图片' : '附件');
  return { key: attachment.id || attachment.src || name, attachment: attachment, kind: kind,
    icon: meta.icon, letter: meta.letter || '', name: name,
    typeLabel: attachmentTypeLabel(attachment), sizeLabel: fmtSize(attachment.size),
    src: attachment.src || ('/file?id=' + encodeURIComponent(attachment.id || '')),
    label: name + '，' + attachmentTypeLabel(attachment) };
}
function fmtSize(b){
  b = b||0;
  if(b >= 1073741824) return (b/1073741824).toFixed(2)+' GB';
  if(b >= 1048576) return (b/1048576).toFixed(1)+' MB';
  if(b >= 1024) return Math.round(b/1024)+' KB';
  return b+' B';
}
async function filesNow(){
  var my = ++filesSeq, p = P();
  var s = 'q='+encodeURIComponent(q)+'&sort='+encodeURIComponent(p.sort||'new');
  if(p.dir) s += '&dir='+encodeURIComponent(p.dir);
  if(p.kind && p.kind!=='all') s += '&mime='+encodeURIComponent(p.kind);
  try{
    var d = await apiTimeout('/api/attachments?'+s);
    if(my !== filesSeq) return;
    var k = JSON.stringify(d);
    reassign(FA, {items:d.items||[], total:d.total||0, bytes:d.bytes||0, files:d.files||0,
          missing:d.missing||0, scanned:d.scanned||0, diskFiles:d.diskFiles||0,
          loaded:true, error:''});
    filesRetry = 0;
    if(k === SRK.v){ paintStatus(); return }
    SRK.v = k;
  }catch(e){
    if(my !== filesSeq) return;
    reassign(FA, {items:FA.items, total:FA.total, bytes:FA.bytes, files:FA.files,
          missing:FA.missing, scanned:FA.scanned, diskFiles:FA.diskFiles,
          loaded:false, error:errText(e)});
    SRK.v = '';
    if(filesRetry < 2){ filesRetry++; setTimeout(filesNow, 1500*filesRetry) }
  }
  render();
}
/* 步骤 7 拆出的叶子：Vue 的 FilesView 直接画 <div class="strip" v-html=...>，
   两条路径共用一份 inner HTML，VDIFF 才能逐字比（步骤 5/6 定下的模式：结构在模板里，
   叶子片段同源）。 */
function attachCardCls(a){
  return 'acard' + (a.missing ? ' gone' : '') + enterCls('a' + a.id);
}
function attachGlyphName(a){
  return KIND[a.kind] || 'clipfile';
}
function attachmentKind(attachment){
  if (attachment.kind) return attachment.kind;
  const mime = attachment.mime || '';
  const group = mime.split('/')[0];
  if (['image', 'audio', 'video', 'text'].includes(group)) return group;
  if (mime.includes('pdf')) return 'pdf';
  if (/sheet|excel/.test(mime)) return 'sheet';
  if (/presentation|powerpoint/.test(mime)) return 'slides';
  if (/word|document/.test(mime)) return 'doc';
  if (/zip|compressed|tar|7z/.test(mime)) return 'archive';
  return 'file';
}
function attachmentRoleLabel(attachment){
  if (attachment.role !== 'original') return '';
  const kind = attachmentKind(attachment);
  return kind === 'image' ? '原始图片' : kind === 'audio' ? '原始录音' : '原始文件';
}
/* 文档类没有可靠的内置渲染器（PDF 会被 CSP 挡、TXT 可能几 MB），但仍要给一个可见的预览页：
   页内显示文件信息，再让用户显式调用系统查看器。以前组件里直接调 bridge，没装查看器时点了像没反应。 */
function openAttachmentNative(id){
  if (!id) return;
  if (!window.Android || !Android.openAttachment) {
    toast('请在 Android App 中打开附件');
    return;
  }
  Android.openAttachment(id);
}
function pickNoteAttachments(noteId){
  if (!window.Android || !Android.pickNoteAttachments) {
    toast('请在 Android App 中添加附件');
    return;
  }
  Android.pickNoteAttachments(noteId);
}
function noteAttachmentsSaved(ok, message){
  toast(message || (ok ? '附件已添加' : '添加附件失败'));
  if (ok) refresh();
}
/* 详情页格子、附件页列表、原来的 openAttach 都走这里：图片/音频/视频在应用内预览，
   Office/PDF/压缩包等 WebView 渲不了的格式交给系统查看器（AttachmentProvider.open）。
   bridge 缺失时不再静默失败，落一个说明页，开发调试时也能看出断在哪。 */
/* 所有格子都开同一个预览层：只有图片/音频/视频能可靠内嵌；PDF、TXT 和其它格式
   一律走文件信息卡 + 「用其他应用打开」——嵌 iframe 会被 /file 的 CSP 挡掉，
   文本动辄几 MB 也不该在 WebView 里 fetch 回来渲染。

   开法与截图整理那边逐字一样（subSheetVue 第二层，不是整页）：两个入口共用同一个组件、同一个外壳，
   预览一关底下那张笔记还在原处（不重建、不跳回顶部）。详情页传 note.id，用来在笔记附件
   缺少 noteOcr 时回落到该笔记的 ocrText（闸门㉗ 钉着调用形状）。 */
function attachmentOcrText(attachment, noteId){
  if (!attachment || attachmentKind(attachment) !== 'image') return '';
  if (attachment.noteOcr) return attachment.noteOcr;
  var id = noteId || attachment.noteId || attachment.id || '';
  var note = id && (S.notes || []).find(function(n){ return n.id === id });
  return (note && note.ocrText) || '';
}
function previewAttachment(attachment, noteId){
  if (!attachment || attachment.missing) {
    toast('附件文件已不在');
    return;
  }
  const kind = attachmentKind(attachment);
  const src = attachment.src || ('/file?id=' + encodeURIComponent(attachment.id || ''));
  const inApp = kind === 'image' || kind === 'audio' || kind === 'video';
  const previewKind = inApp ? kind : 'native';
  attachmentPreview.value = {
    kind: previewKind, id: attachment.id || '', mime: attachment.mime || '',
    name: attachment.name, role: attachmentRoleLabel(attachment),
    typeLabel: attachmentTypeLabel(attachment), sizeLabel: fmtSize(attachment.size),
    src: src, native: !inApp,
    /* 识别原文：图片附件的预览层里可展开看 OCR 出来的原字（AI 整理会改写、
       删掉发件人之类的东西，原文只在这里和搜索命中标签里看得见）。
       /api/attachments 直接带 noteOcr；笔记详情走的是 /api/state 的 notes，
       附件上没有该字段，按 noteId 回落到笔记的 ocrText。 */
    noteOcr: previewKind === 'image' ? attachmentOcrText(attachment, noteId) : ''
  };
  return subSheetVue('attachmentPreview', false, 'attachment-preview');
}
function openAttach(attachment){
  return previewAttachment(attachment);
}
function delAttach(id, name){
  var a = FA.items.find(x => x.id === id);
  askDel('附件「' + (name || (a && a.name) || '') + '」？文件会从存储中删除。', function(){
    api('/api/attach/delete', {id:id}).then(function(r){
      toast(r.ok ? '已删除' : ('删除失败: ' + (r.error||'')));
      if (r.ok) refresh();
    }, function(e){ toast('删除失败: '+e) });
  });
}
function pickFile(){
  if(!window.Android){ toast('文件选择只在 app 内可用'); return; }
  Android.pickFile();
  setTimeout(function(){ filesNow() }, 2500);
  setTimeout(function(){ filesNow() }, 8000);
}

/* 步骤 31：app.js 把下面这些名字挂进 HOST / HOST_KEYS，views/files.js 通过 H.xxx 读它们。
   filesSeq / filesRetry 只在簇内用，导出来是为了闸门⑩ 的「定义了没人用」能看见引用侧。 */
export { FA, filesSeq, filesRetry, KIND, fmtSize, filesNow, attachCardCls, attachGlyphName,
  openAttach, previewAttachment, openAttachmentNative, delAttach, pickFile, attachmentKind,
  attachmentRoleLabel, attachmentTypeLabel, attachmentTile, attachmentPreview,
  pickNoteAttachments, noteAttachmentsSaved }
