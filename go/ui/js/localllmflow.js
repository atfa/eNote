/* 设置页本机模型：系统文件夹授权、导入进度与试运行。 */
import { Vue, V } from './vue.js'
import { S } from './app.js'
import { api, toast } from './netflow.js'

export const local = Vue.reactive({
  status: null,
  importState: null,
  error: '',
  busy: false,
  test: null
});

async function requestLocal(body){
  const r = await api('/api/llm/local', body);
  if (r.status) local.status = r.status;
  if (!r.ok) throw new Error(r.error || '本机模型操作失败');
  return r;
}

export async function loadLocal(){
  if (local.busy) return;
  local.error = '';
  local.busy = true;
  try { await requestLocal() }
  catch(e){ local.error = e.message }
  finally { local.busy = false }
}

export async function testLocal(){
  if (local.busy) return;
  local.busy = true;
  local.error = '';
  local.test = null;
  try {
    const r = await requestLocal({action:'test'});
    local.test = r.reply || '';
  } catch(e){ local.error = e.message }
  finally { local.busy = false }
}

async function waitImport(){
  // 系统选择器停留多久由用户决定；只信任 Android 回传的完成、失败或取消。
  for (;;) {
    const st = JSON.parse(window.Android.modelImportState());
    local.importState = st;
    if (st.state === 'done' || st.state === 'failed' || st.state === 'cancelled') return st;
    if (st.state !== 'picking' && st.state !== 'copying') throw new Error('未能启动模型导入，请重试');
    await new Promise(resolve => setTimeout(resolve, 400));
  }
}

export async function importModelFolder(){
  if (local.busy) return;
  local.busy = true;
  local.error = '';
  local.test = null;
  local.importState = null;
  try {
    if (!window.Android?.pickModelFolder || !window.Android?.modelImportState) {
      throw new Error('请在 eNote Android 应用里选择文件夹');
    }
    window.Android.pickModelFolder();
    const st = await waitImport();
    if (st.state === 'cancelled') return;
    if (st.state !== 'done') throw new Error(st.error || '导入失败');
    // st.dir 是 Java 侧公布的路径：模型已在 Download 里时它就是用户选的那个目录，
    // 否则是复制进应用私有目录的 saf-import。后端只信绝对路径，缺了就自己退回 saf-import。
    const r = await requestLocal(st.dir ? {action: 'import', dir: st.dir} : {action: 'import'});
    S.settings = r.settings;
  } catch(e){ local.error = e.message }
  finally { local.busy = false; local.importState = null }
}

/* 润色模型的私有副本：与本机大模型共用同一份权重时（usingShared）不允许删除。
   eNote 里润色模型优先用 files/polish 私有副本，没有才用笔记侧的 localModelDir。 */
function polishModelShared() {
  try { return !!(window.Android && Android.polishModelShared && Android.polishModelShared()); }
  catch { return false; }
}

function polishModelBytes() {
  try { return Number((window.Android && Android.polishModelBytes && Android.polishModelBytes()) || 0); }
  catch { return 0; }
}

function removePolishModel() {
  if (!(window.Android && Android.removePolishModel)) return;
  const ok = Android.removePolishModel();
  toast(ok ? '已删除应用内的润色模型副本' : '这份模型与笔记侧共用，不能在这里删除');
  V.tick++;
}

export { polishModelShared, polishModelBytes, removePolishModel };
