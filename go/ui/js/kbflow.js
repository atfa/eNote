// go/ui/js/kbflow.js — 知识库页的数据与接口调用。
//
// 数据来自 eNote 自己的 Go 服务（/api/kb/*）。整理是后台任务：这里只轮询
// /api/kb/status，任务本身在服务端串行执行，切页、关弹层、退到后台都不影响。
import { Vue } from './vue.js'
import { api } from './netflow.js'

export const KB = Vue.reactive({
  loaded: false,
  loading: false,
  error: '',
  openError: '',
  total: 0,
  notes: 0,
  mails: 0,
  chars: 0,
  deepAvailable: false,
  model: '',
  sources: [],
  articles: [],
  knowledge: 0,
  auto: false,
  localModel: false,
  onlineAvailable: false,
  localModelName: '',
  onlineModel: '',
  engine: null,
  engineError: '',
  lastBuild: null,
  q: '',
  searching: false,
  searchError: '',
  results: [],
  searchingFor: '',
  job: { state: 'idle', phase: '', total: 0, done: 0, saved: 0, skipped: 0, failed: 0 }
});

export const KBDOC = Vue.reactive({
  key: '',
  kind: '',
  ref: '',
  acct: '',
  openable: true,
  title: '',
  subtitle: '',
  text: '',
  chars: 0,
  indexedAt: '',
  isWiki: false,
  sources: [],
  links: [],
  history: [],
  loading: false,
  error: ''
});

export const KBSEL = Vue.reactive({
  loaded: false,
  loading: false,
  error: '',
  q: '',
  items: [],
  picked: {},
  kind: 'all',
  deep: false,
  provider: 'local',
  force: false,
  busy: false
});

export const KBGRAPH = Vue.reactive({
  loading: false,
  error: '',
  nodes: [],
  edges: []
});

export const KBASK = Vue.reactive({
  q: '',
  provider: 'local',
  busy: false,
  answer: '',
  citations: [],
  error: ''
});

let pollTimer = 0;
let searchSeq = 0;
let queryTimer = 0;

function errText(e){
  return (e && e.message) ? e.message : '请求失败';
}

function isRunning(job){
  return !!job && job.state === 'running';
}

function schedulePoll(){
  if (pollTimer) return;
  pollTimer = setTimeout(async function(){
    pollTimer = 0;
    try {
      const d = await api('/api/kb/status');
      KB.job = d.job || KB.job;
      KB.openError = d.openError || KB.openError;
      if (isRunning(KB.job)) {
        schedulePoll();
        return;
      }
      await kbLoad();
    } catch {
      schedulePoll();
    }
  }, 800);
}

export function kbApply(d){
  KB.openError = d.openError || '';
  KB.total = d.total || 0;
  KB.notes = d.notes || 0;
  KB.mails = d.mails || 0;
  KB.chars = d.chars || 0;
  KB.deepAvailable = !!d.deepAvailable;
  KB.model = d.model || '';
  KB.sources = d.sources || [];
  KB.articles = d.articles || [];
  KB.knowledge = d.knowledge || 0;
  KB.auto = !!d.auto;
  KB.localModel = !!d.localModel;
  KB.onlineAvailable = !!d.onlineAvailable;
  KB.localModelName = d.localModelName || '';
  KB.onlineModel = d.onlineModel || '';
  KB.engine = d.engine || null;
  KB.engineError = d.engineError || '';
  KB.lastBuild = d.lastBuild || null;
  KB.job = d.job || KB.job;
  KB.loaded = true;
}

export async function kbLoad(){
  KB.loading = true;
  KB.error = '';
  try {
    const d = await api('/api/kb/overview');
    if (!d.ok) { KB.error = d.error || '读取知识库失败'; return }
    kbApply(d);
    if (isRunning(KB.job)) schedulePoll();
  } catch(e) {
    KB.error = '读取知识库失败：' + errText(e);
  } finally {
    KB.loading = false;
  }
}

export function kbEnter(force){
  if (force || !KB.loaded) return kbLoad();
  if (isRunning(KB.job)) schedulePoll();
  return Promise.resolve();
}

export function kbQueryNow(){
  clearTimeout(queryTimer);
  const q = String(KB.q || '').trim();
  if (!q) {
    searchSeq++;
    KB.results = [];
    KB.searchError = '';
    KB.searching = false;
    KB.searchingFor = '';
    return;
  }
  const seq = ++searchSeq;
  KB.searching = true;
  KB.searchError = '';
  KB.searchingFor = q;
  api('/api/kb/search?q=' + encodeURIComponent(q)).then(function(d){
    if (seq !== searchSeq) return;
    if (!d.ok) { KB.searchError = d.error || '搜索失败'; KB.results = []; return }
    KB.results = d.items || [];
  }, function(e){
    if (seq !== searchSeq) return;
    KB.searchError = '搜索失败：' + errText(e);
    KB.results = [];
  }).then(function(){
    if (seq !== searchSeq) return;
    KB.searching = false;
  });
}

export function kbQueryInput(){
  clearTimeout(queryTimer);
  searchSeq++;
  queryTimer = setTimeout(kbQueryNow, 280);
}

export function kbRefresh(){
  if (isRunning(KB.job)) return;
  return kbLoad();
}

export async function kbSelectOpen(){
  KBSEL.loaded = false;
  KBSEL.error = '';
  KBSEL.q = '';
  KBSEL.picked = {};
  KBSEL.kind = 'all';
  KBSEL.deep = false;
  KBSEL.force = false;
  await kbSelectLoad();
}

export async function kbSelectLoad(){
  KBSEL.loading = true;
  KBSEL.error = '';
  try {
    const d = await api('/api/kb/sources?q=' + encodeURIComponent(KBSEL.q || ''));
    if (!d.ok) { KBSEL.error = d.error || '读取资料失败'; return }
    KBSEL.items = d.items || [];
    KBSEL.loaded = true;
  } catch(e) {
    KBSEL.error = '读取资料失败：' + errText(e);
  } finally {
    KBSEL.loading = false;
  }
}

export function kbSelectQuery(){
  clearTimeout(queryTimer);
  queryTimer = setTimeout(kbSelectLoad, 280);
}

export function kbToggle(item){
  if (!item || !item.key) return;
  if (KBSEL.picked[item.key]) delete KBSEL.picked[item.key];
  else KBSEL.picked[item.key] = true;
}

export function kbPickAll(kind){
  const list = (KBSEL.items || []).filter(function(it){ return !kind || kind === 'all' || it.kind === kind });
  const all = list.length > 0 && list.every(function(it){ return !!KBSEL.picked[it.key] });
  const next = {};
  if (!all) list.forEach(function(it){ next[it.key] = true });
  KBSEL.picked = next;
}

export function kbPickedCount(){
  return Object.keys(KBSEL.picked).length;
}

export async function kbOrganize(){
  if (KBSEL.busy || isRunning(KB.job)) return;
  const keys = Object.keys(KBSEL.picked);
  if (!keys.length) { KBSEL.error = '请先勾选要整理的资料'; return }
  KBSEL.busy = true;
  KBSEL.error = '';
  try {
    const d = await api('/api/kb/organize', {
      keys: keys, deep: !!KBSEL.deep,
      provider: KBSEL.deep ? KBSEL.provider : '',
      force: !!KBSEL.force
    });
    if (!d.ok) { KBSEL.error = d.error || '整理失败'; return }
    KB.job = d.job || KB.job;
    KBSEL.picked = {};
    KB.q = '';
    KB.results = [];
    schedulePoll();
    return d;
  } catch(e) {
    KBSEL.error = '整理失败：' + errText(e);
  } finally {
    KBSEL.busy = false;
  }
}

export async function kbOpenDoc(key){
  KBDOC.key = key;
  KBDOC.loading = true;
  KBDOC.error = '';
  KBDOC.text = '';
  KBDOC.sources = [];
  KBDOC.links = [];
  KBDOC.isWiki = String(key || '').indexOf('wiki:') === 0;
  if (KBDOC.isWiki) {
    const path = String(key).slice(5);
    try {
      const a = await api('/api/kb/article?path=' + encodeURIComponent(path));
      if (!a.ok) { KBDOC.error = a.error || '读取知识页失败'; return false }
      KBDOC.kind = 'wiki';
      KBDOC.ref = a.path || path;
      KBDOC.acct = '';
      KBDOC.openable = true;
      KBDOC.title = a.title || '';
      KBDOC.subtitle = '由本机或已选模型生成' + (a.confidence ? ' · 置信度 ' + a.confidence : '');
      KBDOC.text = a.text || '';
      KBDOC.chars = a.chars || 0;
      KBDOC.sources = a.sources || [];
      KBDOC.links = a.links || [];
      try {
        const h = await api('/api/kb/history?path=' + encodeURIComponent(a.path || path));
        KBDOC.history = (h && h.ok) ? (h.items || []) : [];
      } catch {
        KBDOC.history = [];
      }
      KBDOC.indexedAt = '';
      return true;
    } catch(e) {
      KBDOC.error = '读取知识页失败：' + errText(e);
      return false;
    } finally {
      KBDOC.loading = false;
    }
  }
  try {
    const d = await api('/api/kb/doc?key=' + encodeURIComponent(key));
    if (!d.ok) { KBDOC.error = d.error || '读取资料失败'; return false }
    KBDOC.kind = d.kind || '';
    KBDOC.ref = d.ref || '';
    KBDOC.acct = d.acct || '';
    KBDOC.openable = d.openable !== false;
    KBDOC.title = d.title || '';
    KBDOC.subtitle = d.subtitle || '';
    KBDOC.text = d.text || '';
    KBDOC.chars = d.chars || 0;
    KBDOC.indexedAt = d.indexedAt || '';
    return true;
  } catch(e) {
    KBDOC.error = '读取资料失败：' + errText(e);
    return false;
  } finally {
    KBDOC.loading = false;
  }
}

export function kbJobLine(){
  const j = KB.job || {};
  if (j.state === 'running') {
    const p = j.phase === 'compiling' ? '建立索引' : '整理资料';
    return p + ' ' + (j.done || 0) + '/' + (j.total || 0);
  }
  if (j.state === 'error') return j.error || '整理失败';
  if (j.state === 'done') return j.message || '整理完成';
  return '';
}

export function kbJobPct(){
  const j = KB.job || {};
  if (!j.total) return 0;
  return Math.min(100, Math.round((j.done || 0) * 100 / j.total));
}

export async function kbCancel(){
  try {
    const d = await api('/api/kb/cancel', {});
    if (!d.ok) return d;
    if (KB.job) KB.job.message = '正在取消';
    schedulePoll();
    return d;
  } catch(e) {
    return { ok: false, error: '取消失败：' + errText(e) };
  }
}

export function kbAskOpen(){
  KBASK.q = '';
  KBASK.provider = 'local';
  KBASK.answer = '';
  KBASK.citations = [];
  KBASK.error = '';
  KBASK.busy = false;
}

export async function kbAskNow(){
  const q = String(KBASK.q || '').trim();
  if (!q) { KBASK.error = '请输入问题'; return }
  if (KBASK.busy) return;
  KBASK.busy = true;
  KBASK.error = '';
  KBASK.answer = '';
  KBASK.citations = [];
  try {
    const d = await api('/api/kb/ask', {
      q: q, provider: KBASK.provider,
      allowOnline: KBASK.provider === 'online'
    });
    if (!d.ok) { KBASK.error = d.error || '问答失败'; return }
    KBASK.answer = d.answer || '';
    KBASK.citations = d.citations || [];
  } catch(e) {
    KBASK.error = '问答失败：' + errText(e);
  } finally {
    KBASK.busy = false;
  }
}

/* 知识页正文的轻量 Markdown 切块：只认标题、列表、引用、粗体/代码。
   不用 v-html（闸门㉓），模板按块渲染，行内样式走 span 的 class。 */
function kbInline(text){
  const segs = [];
  let rest = String(text || '');
  const mark = /(\*\*[^*]+\*\*|`[^`]+`)/;
  while (rest) {
    const m = rest.match(mark);
    if (!m) { segs.push({ t: rest, b: false }); break }
    if (m.index > 0) segs.push({ t: rest.slice(0, m.index), b: false });
    const token = m[0];
    if (token.startsWith('**')) segs.push({ t: token.slice(2, -2), b: true });
    else segs.push({ t: token.slice(1, -1), b: true });
    rest = rest.slice(m.index + token.length);
  }
  return segs.length ? segs : [{ t: '', b: false }];
}

export function kbMarkdownBlocks(text, skipTitle){
  const blocks = [];
  let para = null;
  function flush(){
    if (para) { blocks.push(para); para = null }
  }
  String(text || '').split(/\r?\n/).forEach(function(raw){
    const line = raw.replace(/\s+$/, '');
    const trimmed = line.trim();
    if (!trimmed) { flush(); return }
    if (/^#\s+/.test(trimmed)) {
      flush();
      const t = trimmed.replace(/^#\s+/, '');
      if (skipTitle && t === skipTitle) return;
      blocks.push({ type: 'h1', segs: kbInline(t) });
      return;
    }
    if (/^##\s+/.test(trimmed)) { flush(); blocks.push({ type: 'h2', segs: kbInline(trimmed.replace(/^##\s+/, '')) }); return }
    if (/^###\s+/.test(trimmed)) { flush(); blocks.push({ type: 'h3', segs: kbInline(trimmed.replace(/^###\s+/, '')) }); return }
    if (/^[-*]\s+/.test(trimmed)) { flush(); blocks.push({ type: 'li', segs: kbInline(trimmed.replace(/^[-*]\s+/, '')) }); return }
    if (/^\d+[.)]\s+/.test(trimmed)) { flush(); blocks.push({ type: 'li', segs: kbInline(trimmed.replace(/^\d+[.)]\s+/, '')) }); return }
    if (/^>\s?/.test(trimmed)) { flush(); blocks.push({ type: 'quote', segs: kbInline(trimmed.replace(/^>\s?/, '')) }); return }
    if (para) para.segs = para.segs.concat(kbInline(trimmed));
    else para = { type: 'p', segs: kbInline(trimmed) };
  });
  flush();
  return blocks;
}

export async function kbAutoToggle(){
  const next = !KB.auto;
  try {
    const d = await api('/api/kb/auto', { on: next });
    if (d.ok) KB.auto = !!d.auto;
    return d;
  } catch(e) {
    return { ok: false, error: '自动索引设置失败：' + errText(e) };
  }
}

export async function kbGraphLoad(){
  KBGRAPH.loading = true;
  KBGRAPH.error = '';
  try {
    const d = await api('/api/kb/graph');
    if (!d.ok) { KBGRAPH.error = d.error || '读取关联失败'; return }
    KBGRAPH.nodes = d.nodes || [];
    KBGRAPH.edges = d.edges || [];
  } catch(e) {
    KBGRAPH.error = '读取关联失败：' + errText(e);
  } finally {
    KBGRAPH.loading = false;
  }
}

export function kbGraphRows(){
  const byId = {};
  (KBGRAPH.nodes || []).forEach(function(n){ byId[n.id] = n });
  return (KBGRAPH.edges || []).map(function(e){
    const from = byId[e.from] || { label: e.from };
    const to = byId[e.to] || { label: e.to };
    return { from: from.label, to: to.label, kind: e.kind === 'source' ? '来源' : '关联' };
  });
}
