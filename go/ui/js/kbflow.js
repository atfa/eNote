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
  busy: false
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
    const d = await api('/api/kb/organize', { keys: keys, deep: !!KBSEL.deep });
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
