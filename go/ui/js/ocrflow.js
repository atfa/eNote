/* 设置页「本地 OCR」：引擎开关（vivo / PaddleOCR）与 PP-OCR 模型导入。
   契约同 localllmflow.js：本模块顶层只碰 vue.js 的 Vue 与自己新建的 reactive 盒子，
   app.js 的 S / netflow 的 api 只在函数体里读，避免循环依赖。 */
import { Vue } from './vue.js'
import { S } from './app.js'
import { api } from './netflow.js'

export const ocr = Vue.reactive({
  busy: false,
  error: '',
  importState: null
});

/* 引擎名归一化：Java 与 Go 都认 "paddle"，其它一律当 vivo（Go 的 normalize 也会兜）。 */
function engine(){ return (S.settings && S.settings.ocrEngine) || 'vivo' }
function modelDir(){ return (S.settings && S.settings.ocrModelDir) || '' }

async function save(patch){
  const r = await api('/api/settings', patch);
  if (!r.ok) throw new Error(r.error || '保存失败');
  S.settings = r.settings;
  // Java 那边按 mtime 缓存 settings.json，切引擎要显式告诉它作废，否则这一轮还用旧引擎。
  if (window.Android?.setOcrEngine) window.Android.setOcrEngine(patch.ocrEngine || engine());
  return r;
}

export async function setOcrEngine(name){
  if (ocr.busy || name === engine()) return;
  ocr.busy = true; ocr.error = '';
  try { await save({ ocrEngine: name }) }
  catch(e){ ocr.error = e.message }
  finally { ocr.busy = false }
}

/**
 * 导入 PP-OCR 模型：系统选择器挑 Download 里的模型目录 → Java 校验/复制 →
 * 把目录写进 ocrModelDir 并顺手把引擎切到 paddle。
 * 轮询的耐心全交给 Java 的状态机：只有 done/failed/cancelled 才结束，picking/copying
 * 就一直等（用户可能在选择器里翻很久）。
 */
export async function importOcrModel(){
  if (ocr.busy) return;
  ocr.busy = true; ocr.error = ''; ocr.importState = null;
  try {
    if (!window.Android?.pickOcrModelFolder || !window.Android?.ocrModelImportState) {
      throw new Error('请在 eNote Android 应用里选择模型目录');
    }
    window.Android.pickOcrModelFolder();
    let st = null;
    for (;;) {
      st = JSON.parse(window.Android.ocrModelImportState());
      ocr.importState = st;
      if (st.state === 'done' || st.state === 'failed' || st.state === 'cancelled') break;
      if (st.state !== 'picking' && st.state !== 'copying') throw new Error('未能启动模型导入，请重试');
      await new Promise(r => setTimeout(r, 400));
    }
    if (st.state === 'cancelled') return;
    if (st.state !== 'done') throw new Error(st.error || '导入失败');
    await save({ ocrModelDir: st.dir, ocrEngine: 'paddle' });
  } catch(e){ ocr.error = e.message }
  finally { ocr.busy = false; ocr.importState = null }
}

export { engine, modelDir };
