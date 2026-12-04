/* ChatGPT 提供方那一块（设置页里「模型提供方 / 登录 / 模型列表」）从 views/settings.js 提到模块级。

   为什么要搬：模板里那几个处理函数（setProvider、pasteOpenAI、setChatGPTModel）以前只活在
   setup() 的作用域里 —— 闸门⑮ 认的是 app.js 的导出表，模板调了一个不在表里的名字就是
   「点了没反应」那一类（P12）。函数要进导出表，就不能再是 setup 的闭包，于是整块（oa 状态 +
   六个函数）一起搬到这里，settings.js 只管摆 UI。

   oa 从「每次 setup 新建一个」变成模块级单例：设置页同时只有一份，且这份状态本来就该跨弹层
   留着（关掉设置再打开，不必重新拉一遍模型列表）。onMounted/onUnmounted 仍留在 settings.js，
   通过 openAIMount / openAIUnmount 开关那个 1.5s 轮询。 */
import { Vue } from './vue.js'
import { S } from './app.js'
import { api } from './netflow.js'

const { reactive } = Vue

export const oa = reactive({status:null, models:[], error:'', callbackURL:'', busy:false, modelBusy:false, saving:false});

export const wb = reactive({status:null, error:'', busy:false});
let checkingWB = false;
let wbRevision = 0;

async function loadWorkBuddy(){
  if (checkingWB || wb.busy) return;
  checkingWB = true;
  const revision = wbRevision;
  try {
    const status = await api('/api/workbuddy/status');
    if (revision === wbRevision) wb.status = status;
  } catch(e){ if (revision === wbRevision) wb.error = `状态读取失败：${e.message}` }
  finally { checkingWB = false }
}

export async function workBuddyLogin(){
  if (wb.busy) return;
  wb.error = '';
  wb.busy = true;
  ++wbRevision;
  try {
    if (!window.Android?.openWorkBuddyLogin) throw new Error('请在 eNote Android 应用中连接 WorkBuddy');
    const r = await api('/api/workbuddy/login', {});
    if (!r.ok || !r.url) throw new Error(r.error || '无法开始 WorkBuddy 登录');
    wb.status = {...wb.status, pending:true, error:''};
    if (!window.Android.openWorkBuddyLogin(r.url)) {
      const cancelled = await api('/api/workbuddy/cancel', {});
      if (cancelled.ok) wb.status = {...wb.status, pending:false};
      throw new Error('无法打开 WorkBuddy 登录页面');
    }
  } catch(e){ wb.error = e.message }
  finally { wb.busy = false }
}

export async function workBuddyLogout(){
  if (wb.busy) return;
  wb.error = '';
  wb.busy = true;
  ++wbRevision;
  try {
    const r = await api(wb.status?.pending ? '/api/workbuddy/cancel' : '/api/workbuddy/logout', {});
    if (!r.ok) throw new Error(r.error || '无法取消或断开 WorkBuddy 连接');
    wb.status = null;
  } catch(e){ wb.error = e.message }
  finally { wb.busy = false; await loadWorkBuddy() }
}

let mounted = false;
let timer;
let checkingStatus = false;

export async function loadOpenAI(){
  if (checkingStatus) return;
  checkingStatus = true;
  try {
    oa.status = await api('/api/openai/status');
    if (mounted && oa.status.authorized && !oa.status.pending && !oa.models.length) await loadModels();
  } catch(e){ oa.error = `状态读取失败：${e.message}` }
  finally { checkingStatus = false }
}
export async function loadModels(){
  if (oa.modelBusy || !oa.status?.authorized || oa.status.pending) return;
  oa.modelBusy = true;
  oa.error = '';
  try {
    const r = await api('/api/openai/models');
    if(!r.ok) throw new Error(r.error || '模型列表读取失败');
    oa.models = r.models;
  } catch(e){ oa.error = e.message }
  finally { oa.modelBusy = false }
}
export async function openAILogin(){
  oa.error = '';
  oa.busy = true;
  try {
    if (!window.Android?.openOpenAILogin) throw new Error('请在 eNote Android 应用中连接 ChatGPT');
    const r = await api('/api/openai/login', {});
    if (!r.ok || !r.url) throw new Error(r.error || '无法开始 ChatGPT 登录');
    if (!window.Android.openOpenAILogin(r.url)) throw new Error('无法打开登录页面');
    oa.models = [];
    oa.status = {...oa.status, pending:true};
  } catch(e){ oa.error = e.message }
  finally { oa.busy = false }
}
export async function pasteOpenAI(){
  const url = oa.callbackURL.trim();
  if (!url || oa.busy) return;
  oa.callbackURL = '';
  oa.error = '';
  oa.busy = true;
  try {
    const result = await api('/api/openai/callback', {url});
    if (!result.ok) throw new Error(result.error || '无法完成 ChatGPT 登录');
    await loadOpenAI();
  } catch(e){ oa.error = e.message }
  finally { oa.busy = false }
}
export async function openAILogout(){
  oa.error = '';
  oa.busy = true;
  try {
    const r = await api('/api/openai/logout', {});
    if(!r.ok) throw new Error(r.error || '退出失败');
    oa.models = [];
    await loadOpenAI();
    oa.error = r.warning || '';
  } catch(e){ oa.error = e.message }
  finally { oa.busy = false }
}
export async function saveProvider(patch){
  if (oa.saving) return;
  oa.error = '';
  oa.saving = true;
  try {
    const r = await api('/api/settings', patch);
    if(!r.ok) throw new Error(r.error || '保存失败');
    S.settings = r.settings;
  } catch(e){ oa.error = e.message }
  finally { oa.saving = false }
}
export async function setProvider(provider){
  if (S.settings.provider === provider) return;
  await saveProvider({provider});
  if (S.settings.provider === 'chatgpt') await loadOpenAI();
  if (S.settings.provider === 'workbuddy') await loadWorkBuddy();
}
export function setChatGPTModel(chatGPTModel){
  return saveProvider({chatGPTModel});
}

/* 弹层挂载期间才轮询授权状态；卸载就停，否则一个关掉的设置页会一直每 1.5s 打一次接口。 */
export function openAIMount(){
  mounted = true;
  if (S.settings.provider === 'chatgpt') loadOpenAI();
  if (S.settings.provider === 'workbuddy') loadWorkBuddy();
  clearInterval(timer);
  timer = setInterval(()=>{
    if (oa.status?.pending) loadOpenAI();
    if (S.settings.provider === 'workbuddy' && wb.status?.pending) loadWorkBuddy();
  }, 1500);
}
export function openAIUnmount(){
  mounted = false;
  clearInterval(timer);
}
