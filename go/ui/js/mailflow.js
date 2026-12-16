// go/ui/js/mailflow.js — 邮件模块的客户端状态与接口调用。
//
// 范围（第一阶段）：单账号的收件箱列表、正文、附件下载。后台收取、待办提取在后续阶段。
//
// 循环依赖契约（同 js/filesflow.js 文件头）：本模块顶层只碰 vue.js 的 Vue 与
// 自己新建的 reactive 盒子；app.js 的 refresh 与 netflow 的 api 只在函数体里读。
import { Vue } from './vue.js'
import { api } from './netflow.js'
/* 存完笔记要让笔记页与统计数据跟上。与 filesflow 一样从 app.js 取 refresh：
   两边都只在函数体里读，模块求值期谁都不碰对面（循环依赖契约见文件头）。 */
import { refresh } from './app.js'

/* 账号摘要：服务端从不回传授权码，hasSecret 只表示「已保存过」。
   secret 是输入框里的原文，保存成功后清空。 */
export const MAIL = Vue.reactive({
  loaded: false,
  configured: false,
  hasSecret: false,
  host: '',
  port: 993,
  security: 'tls',
  username: '',
  fromName: '',
  secret: '',
  checkedAt: '',
  error: '',
  busy: false,
  testMs: 0,
  testLine: '',
  testBody: ''
});

/* 列表与正文的状态。items 按 UID 倒序（新邮件在前），before 是分页游标。 */
export const MAILLIST = Vue.reactive({
  loaded: false,
  items: [],
  total: 0,
  hasMore: false,
  syncedAt: '',
  busy: false,
  syncing: false,
  error: '',
  notice: ''
});

/* 打开的邮件详情：uid 为 0 表示没有打开任何一封。 */
export const MAILDETAIL = Vue.reactive({
  uid: 0,
  loading: false,
  error: '',
  subject: '',
  from: [],
  to: [],
  dateText: '',
  bodyText: '',
  bodyKind: '',
  attachments: [],
  /* 下载结果：Java 侧回调写入，正文页底部显示一行。 */
  downloadLine: '',
  downloadOK: false,
  /* 添加到笔记：savedNoteId 非空表示已经存过，按钮换成「打开笔记」。 */
  saving: false,
  savedNoteId: '',
  saveError: ''
});

const SECURITY_PORTS = { tls: 993, starttls: 143, none: 143 };
export const SECURITY_LABELS = [
  { v: 'tls', text: 'TLS' },
  { v: 'starttls', text: 'STARTTLS' },
  { v: 'none', text: '不加密' }
];

const PAGE = 50;

/* ---------- 账号配置 ---------- */

export async function mailConfigLoad(){
  MAIL.busy = true;
  try {
    const d = await api('/api/mail/config');
    applyConfig(d);
    MAIL.loaded = true;
  } catch(e) {
    MAIL.loaded = false;
    MAIL.error = '读取邮箱配置失败：' + errText(e);
  } finally {
    MAIL.busy = false;
  }
}

function applyConfig(d){
  MAIL.configured = !!d.configured;
  MAIL.hasSecret = !!d.hasSecret;
  MAIL.host = d.host || '';
  MAIL.port = d.port || 993;
  MAIL.security = d.security || 'tls';
  MAIL.username = d.username || '';
  MAIL.fromName = d.fromName || '';
  MAIL.checkedAt = d.checkedAt || '';
}

/* 切加密方式时顺手改端口：993/143 是行业默认值，用户仍可手改。
   只在端口还是「上一种方式的默认值」时才改，否则会把用户自己填的端口冲掉。 */
export function mailSetSecurity(v){
  const prev = SECURITY_PORTS[MAIL.security];
  const keepCustom = MAIL.port && MAIL.port !== prev;
  MAIL.security = v;
  if (!keepCustom) MAIL.port = SECURITY_PORTS[v] || 993;
}

function patch(){
  const out = {
    host: String(MAIL.host || '').trim(),
    port: parseInt(MAIL.port, 10) || 0,
    security: MAIL.security,
    username: String(MAIL.username || '').trim(),
    fromName: String(MAIL.fromName || '').trim()
  };
  /* 授权码只在用户真输了东西时才发：空串表示「沿用已保存的」，不能当成「清空」。 */
  if (MAIL.secret) out.password = String(MAIL.secret);
  return out;
}

export async function mailConfigSave(){
  if (MAIL.busy) return;
  MAIL.busy = true;
  MAIL.error = '';
  try {
    const d = await api('/api/mail/config', patch());
    if (!d.ok) { MAIL.error = d.error || '保存失败'; return }
    applyConfig(d);
    MAIL.secret = '';
    MAIL.testLine = '已保存';
  } catch(e) {
    MAIL.error = '保存失败：' + errText(e);
  } finally {
    MAIL.busy = false;
  }
}

/* 清除账号：连缓存一起删。换邮箱、授权码泄露、卸载前都走这里。 */
export async function mailLogout(){
  if (MAIL.busy) return;
  MAIL.busy = true;
  MAIL.error = '';
  try {
    const d = await api('/api/mail/logout', {});
    if (!d.ok) { MAIL.error = d.error || '清除失败'; return }
    applyConfig(d);
    MAIL.secret = '';
    MAIL.testLine = '已清除';
    MAIL.testBody = '';
    MAILLIST.items = [];
    MAILLIST.total = 0;
    MAILLIST.hasMore = false;
    MAILLIST.syncedAt = '';
    MAILLIST.loaded = false;
  } catch(e) {
    MAIL.error = '清除失败：' + errText(e);
  } finally {
    MAIL.busy = false;
  }
}

/* 测试连接：先按输入框里的值测（未保存也能验证），服务端只在成功后记验证时间。
   SELECT 走只读，不会把服务器上的邮件标成已读。 */
export async function mailTest(){
  if (MAIL.busy) return;
  MAIL.busy = true;
  MAIL.error = '';
  MAIL.testLine = '';
  MAIL.testBody = '';
  try {
    const d = await api('/api/mail/test', patch());
    MAIL.testMs = d.ms || 0;
    if (!d.ok) {
      MAIL.testLine = '连接失败';
      MAIL.testBody = d.error || '';
      return;
    }
    MAIL.testLine = '连接成功（' + MAIL.testMs + ' ms）';
    if (d.config) MAIL.checkedAt = d.config.checkedAt || MAIL.checkedAt;
  } catch(e) {
    MAIL.testLine = '连接失败';
    MAIL.testBody = errText(e);
  } finally {
    MAIL.busy = false;
  }
}

/* ---------- 列表 ---------- */

/* mailSync 拉新邮件再读列表。顺序有讲究：先同步再读缓存，
   否则第一次打开时缓存是空的，用户会看到「暂无邮件」再刷新一次才出现。 */
export async function mailSync(){
  if (MAILLIST.syncing) return;
  MAILLIST.syncing = true;
  MAILLIST.error = '';
  MAILLIST.notice = '';
  try {
    const r = await api('/api/mail/sync', {});
    if (!r.ok) { MAILLIST.error = r.error || '收取失败'; return }
    if (r.rebuilt) MAILLIST.notice = '邮箱已重建，共 ' + r.total + ' 封';
    else if (r.fetched > 0) MAILLIST.notice = '新收 ' + r.fetched + ' 封';
    else MAILLIST.notice = '没有新邮件';
    await mailListLoad(true);
  } catch(e) {
    MAILLIST.error = errText(e);
  } finally {
    MAILLIST.syncing = false;
  }
}

export async function mailListLoad(reset){
  if (MAILLIST.busy) return;
  MAILLIST.busy = true;
  if (reset) MAILLIST.error = '';
  try {
    const before = reset || !MAILLIST.items.length
      ? 0 : MAILLIST.items[MAILLIST.items.length - 1].uid;
    const d = await api('/api/mail/list?limit=' + PAGE + (before ? '&before=' + before : ''));
    if (!d.ok) { MAILLIST.error = d.error || '读取列表失败'; return }
    const items = reset || !MAILLIST.items.length
      ? (d.items || []) : MAILLIST.items.concat(d.items || []);
    MAILLIST.items = items;
    MAILLIST.total = d.total || 0;
    MAILLIST.hasMore = !!d.hasMore;
    MAILLIST.syncedAt = d.syncedAt || '';
    MAILLIST.loaded = true;
  } catch(e) {
    MAILLIST.error = errText(e);
  } finally {
    MAILLIST.busy = false;
  }
}

/* 本地的「已存成笔记」标记：存完立刻标上，不等重新拉列表。
   列表与正文共用同一个事实源（mailHeader.NoteID），两处都改。 */
function markMailSaved(uid, noteID){
  if (!uid || !noteID) return;
  MAILLIST.items = MAILLIST.items.map(function(m){
    return m.uid === uid ? Object.assign({}, m, { noteId: noteID }) : m;
  });
}

/* 本地的「已读」标记：改一行而不是重拉列表，未读点当场消失。
   列表与正文共用同一个事实源（mailHeader.Seen）。 */
function setMailSeen(uid, seen){
  MAILLIST.items = MAILLIST.items.map(function(m){
    return m.uid === uid ? Object.assign({}, m, { seen: seen }) : m;
  });
}

/* 邮件页打开时调用：只读本地缓存，不自动连服务器。
   以前这里会在缓存为空时自动 syncMailbox —— 每次重开 app 都要等一次 IMAP 往返，
   用户看到的是「永远在读」。收取是显式动作（顶部的「收取」按钮），进页只读本地。 */
export async function mailEnter(){
  if (!MAIL.loaded) await mailConfigLoad();
  if (!MAIL.configured) return;
  await mailListLoad(true);
}

/* ---------- 正文 ---------- */

/* 打开正文即标已读。本地先行：反过来的话用户要盯着未读点等一次 IMAP 往返。
   服务器写入失败时把点还回去并说明原因：界面显示已读、服务器还是未读，
   换个客户端看到的就是两套状态。 */
export async function mailMarkRead(uid){
  if (!uid) return;
  const row = MAILLIST.items.find(function(m){ return m.uid === uid });
  if (!row || row.seen) return;
  setMailSeen(uid, true);
  try {
    const d = await api('/api/mail/read', { uid: uid });
    if (!d.ok) {
      setMailSeen(uid, false);
      MAILLIST.notice = '未读标记没能写到服务器：' + (d.error || '未知原因');
      return;
    }
    /* 回包期间列表可能被重拉过（切页再回来），那一份还没带上这个旗标：
       写成功后再落一次，免得未读点闪回来。 */
    setMailSeen(uid, true);
  } catch(e) {
    setMailSeen(uid, false);
    MAILLIST.notice = '未读标记没能写到服务器：' + errText(e);
  }
}

export async function mailOpen(uid){
  if (!uid) return;
  MAILDETAIL.uid = uid;
  MAILDETAIL.loading = true;
  MAILDETAIL.error = '';
  MAILDETAIL.bodyText = '';
  MAILDETAIL.attachments = [];
  MAILDETAIL.downloadLine = '';
  MAILDETAIL.downloadOK = false;
  MAILDETAIL.saving = false;
  MAILDETAIL.savedNoteId = '';
  MAILDETAIL.saveError = '';
  try {
    const d = await api('/api/mail/msg?uid=' + uid);
    if (MAILDETAIL.uid !== uid) return;   // 用户已经换了一封，丢弃迟到的回包
    if (!d.ok) { MAILDETAIL.error = d.error || '读取正文失败'; return }
    MAILDETAIL.subject = d.subject || '';
    MAILDETAIL.from = d.from || [];
    MAILDETAIL.to = d.to || [];
    MAILDETAIL.dateText = d.dateText || '';
    MAILDETAIL.bodyText = d.bodyText || '';
    MAILDETAIL.bodyKind = d.bodyKind || '';
    MAILDETAIL.attachments = d.attachments || [];
    /* 服务端记了「这封邮件已存成哪条笔记」：重开 app 也不会又冒出「添加到笔记」。 */
    MAILDETAIL.savedNoteId = d.noteId || '';
    /* 正文拿到了才标已读：读不到正文的失败不算看过。
       不等回包：已读请求慢不该让正文页多转一圈。 */
    mailMarkRead(uid);
  } catch(e) {
    if (MAILDETAIL.uid === uid) MAILDETAIL.error = errText(e);
  } finally {
    if (MAILDETAIL.uid === uid) MAILDETAIL.loading = false;
  }
}

/* 附件下载：点「下载」后由 Java 侧接管（WebView 的 DownloadListener），
   字节不进 JS（大文件会把内存顶爆）。结果从 Java 经 window.__enoteMailDownload 回来，
   这里把它转成页面上的轻提示。 */
export function mailAttachURL(uid, part){
  return '/api/mail/att?uid=' + encodeURIComponent(uid) + '&part=' + encodeURIComponent(part);
}

/* Java 侧 WebDownloads 的落地回调。失败时必须说清原因：
   下载失败而界面一动不动，用户只会以为按钮坏了。 */
window.__enoteMailDownload = function(ok, message){
  MAILDETAIL.downloadLine = message || (ok ? '已保存' : '下载失败');
  MAILDETAIL.downloadOK = !!ok;
};

/* 把当前邮件存成笔记：服务端把正文与附件落库，返回新笔记的 id。
   成功后按钮换成「打开笔记」—— 重复点会存出多条一模一样的笔记，
   而这正是用户在长正文页上最容易误触的地方。 */
export async function mailToNote(){
  if (MAILDETAIL.saving || MAILDETAIL.savedNoteId || !MAILDETAIL.uid) return;
  MAILDETAIL.saving = true;
  MAILDETAIL.saveError = '';
  try {
    const d = await api('/api/mail/to-note', { uid: MAILDETAIL.uid });
    if (!d.ok) { MAILDETAIL.saveError = d.error || '保存失败'; return }
    MAILDETAIL.savedNoteId = d.noteId || '';
    markMailSaved(MAILDETAIL.uid, MAILDETAIL.savedNoteId);
    /* 服务端返回 already = 这封邮件早就存过（重复点、或另一个入口已经存过）。
       此时不能当新存成功提示，否则用户以为又多了一条。 */
    if (d.already) MAILDETAIL.saveError = '这封邮件已存过笔记，已为你打开';
    /* 笔记页、统计、待办都要跟着变：新笔记是排队中/解析中/已完成三态流转，
       不主动刷一次的话，用户关掉弹层看到的还是保存前的列表。 */
    refresh(true);
    /* 附件部分失败时正文已经存进去了，要说清楚 —— 否则用户以为附件也进来了。 */
    if (d.failed > 0) MAILDETAIL.saveError = d.attached + ' 个附件已保存，' + d.failed + ' 个失败';
  } catch(e) {
    MAILDETAIL.saveError = errText(e);
  } finally {
    MAILDETAIL.saving = false;
  }
}

function errText(e){
  return (e && e.message) || String(e);
}
