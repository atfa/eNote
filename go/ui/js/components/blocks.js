/* 统计页 / 设置页的整块卡片（S3 步骤 16b）：步骤 10 把这些块整块交给 app.js 的
   `*HTML` 字符串函数、模板里一个 v-html 插进去，理由是「两条渲染路径共用同一份字符串，
   零漂移面」。步骤 11 删掉遗留渲染器之后只剩 Vue 一条路径，字符串函数就纯属负担：
   闸门⑮ 编译模板时那块结构是一个字符串（卡片少个 `.kv` 它看不见）、卡里的按钮写成
   字符串里的内联 onclick（绕过闸门① 的导出表核对，P12「点了没反应」那一类）。

   翻译规则同 leaf.js：类名冻结（D15），产出的 DOM 与迁移前逐字一致；元素之间的字面空格
   用 `{{ ' ' }}` 显式写；「三段拼接」的文本（`3 / 2`）写成 `{{ a }} / {{ b }}`，
   中间那个 ` / ` 不是纯空白，Vue 的 whitespace:'condense' 不会吃掉它。

   闸门⑮ 每个文件只取第一处 components 注册表当整份文件的名单，所以全量名单写在下面
   这行注释里；运行时每个组件仍各自注册自己模板里用到的那些。
   components: { Ico, KvRow, OcrReady, StatsHero, StatsLi, StatsNotesCard, StatsRunCard,
                 SettingsOcrCard, SettingsSttCard, SettingsLocalCard } */
import { Vue } from '../vue.js'
const { computed, inject, onMounted } = Vue
import { Ico, KvRow, OcrReady } from './leaf.js'
import { local, loadLocal, testLocal, importModelFolder } from '../localllmflow.js'
import { ocr, setOcrEngine, importOcrModel, engine as ocrEngine, modelDir as ocrModelDir } from '../ocrflow.js'

/* 我的页顶部整块：logo + 一句话 + 右上角齿轮（.hero 这个壳也在组件里，消费方只写一个标签）。
   统计数字全部交给下面的统计卡（这一页叫「我的」，首页只讲「我是谁 / 我的数据」），
   设置入口是那颗齿轮：它开的是设置弹层，与顶栏搜索/排序同一套 pageSheetVue。 */
export const StatsHero = {
  name: 'StatsHero',
  components: { Ico },
  setup(){ const H = inject('H'); return { H, } },
  template: `
<div class="hero"><button class="hero-gear" type="button" aria-label="设置" @click="H.settingsSheet()"><ico n="settings"/></button><div class="hrow"><div class="hlogo"><img src="/icon.png" alt=""></div><div><h1>懒得记</h1><p>分享即笔记</p></div></div></div>`
};

/* 设置弹层里的功能入口行（左图标 + 标题/副标题 + 右箭头）。原来住在 views/stats.js，
   「我的」页改版后设置类入口都搬进设置弹层，两个视图共用就搬进 blocks.js。 */
export const StatsLi = {
  name: 'StatsLi',
  components: { Ico },
  props: { icon: String, title: String, sub: String, danger: Boolean },
  emits: ['go'],
  // 末尾逗号不是风格：闸门⑮ 认的是 setup() 返回里的 `H,`，写成 return { H } 它认不出。
  setup(){ const H = inject('H'); return { H, } },
  template: `
  <button class="li mine-action" :class="{danger}" type="button" @click="$emit('go')">
    <span class="lico"><ico :n="icon"/></span>
    <span class="mine-action-copy"><b>{{ title }}</b><span v-if="sub">{{ sub }}</span></span>
    <span class="mine-chevron" aria-hidden="true">›</span>
  </button>`
};

/* 笔记状态卡内容（卡壳由消费方写）：六行 kv，无 handler（本地数据占用原来在 hero 的
   胶囊里，hero 改版后挪到这里 —— 它本来就是「我的数据」的一部分）。 */
export const StatsNotesCard = {
  name: 'StatsNotesCard',
  components: { KvRow },
  props: ['st'],
  setup(){ const H = inject('H'); return { H, } },
  template: `
<h2>笔记状态</h2><kv-row k="AI 解析完成" :v="st.notes.done"/><kv-row k="仅存原文" :v="st.notes.raw"/><kv-row k="解析失败" :v="st.notes.error"/><kv-row k="队列中" :v="(st.notes.queued||0)+(st.notes.parsing||0)"/><kv-row k="附件缺失文件" :v="st.attach.missing||0"/><kv-row k="本地数据占用" :v="H.fmtSize(st.bytes)"/>`
};

/* 我的页的运行状态与技术信息。 */
/* 运行详情不再折叠（P19）：这一组就住在设置弹层的「运行与诊断」里，折叠多一次点击，
   连「运行详情」这个小标题也是多余的（上面的分组标题已经说了它是什么）。 */
export const StatsRunCard = {
  name: 'StatsRunCard',
  components: { KvRow, OcrReady },
  props: ['i'],
  template: `
<div class="mine-status">
  <kv-row k="本机 OCR"><ocr-ready :ready="i.ocrReady"/></kv-row>
  <kv-row k="Go 服务" :v="i.server"/>
  <kv-row k="Go / 运行时长">{{ (i.go || '') + ' / ' + (i.uptimeS || 0) + 's' }}</kv-row>
  <kv-row k="时区" :v="i.tz"/>
  <kv-row k="解析队列">{{ (i.queue || 0) + ' 条待处理' }}</kv-row>
</div>`
};

/* 设置页「本地 OCR」卡：引擎状态 + 引擎信息 + 一段说明。 */
export const SettingsOcrCard = {
  name: 'SettingsOcrCard',
  components: { KvRow, OcrReady },
  setup(){
    const H = inject('H');
    /* 引擎与模型目录都是 S.settings 的投影：Go 的 normalize 会把不认识的值收回 vivo，
       所以这里只读不兜底，显示的和存的是同一个来源。 */
    const eng = computed(() => ocrEngine());
    const dir = computed(() => ocrModelDir());
    const dirName = computed(() => {
      const d = dir.value; if (!d) return '';
      const i = d.lastIndexOf('/'); return i >= 0 ? d.slice(i + 1) : d;
    });
    const busyText = computed(() => {
      const s = ocr.importState;
      if (s?.state === 'picking') return '请在系统文件选择器里选中模型目录，再点「使用此目录」。';
      if (s?.state === 'copying') return '正在复制模型…';
      return '';
    });
    return { H, ocr, eng, dir, dirName, busyText, setOcrEngine, importOcrModel };
  },
  template: `
<kv-row k="引擎状态"><ocr-ready :ready="H.S.ocrReady"/></kv-row>
<kv-row k="引擎信息">{{ H.S.ocrInfo || 'vivo 离线 OCR' }}</kv-row>
<div class="seg" aria-label="OCR 引擎" style="margin-top:var(--s2)">
  <button :class="eng==='vivo'?'on':''" :disabled="ocr.busy" @click="setOcrEngine('vivo')">vivo 内置</button>
  <button :class="eng==='paddle'?'on':''" :disabled="ocr.busy" @click="setOcrEngine('paddle')">PaddleOCR</button>
</div>
<div class="fhint" v-if="eng==='paddle'">PP-OCRv6 small：认字比 vivo 多、略慢。默认用安装包内置的模型；要用别的模型目录就在下面导入。</div>
<div class="fhint" v-else>系统自带那套（含手写 / 竖排模型），速度快。笔记卡片上的「↻ 重新识别图片」用的也是它或 PaddleOCR，取决于上面的选择。</div>
<div class="acts">
  <button class="btn pri" type="button" @click="importOcrModel()" :disabled="ocr.busy">导入 PP-OCR 模型…</button>
</div>
<div class="fhint" v-if="dir">当前模型目录：{{ dirName }}</div>
<div class="body" role="status" v-if="ocr.busy">{{ busyText || '正在处理…' }}</div>
<div class="body" role="status" v-if="ocr.error">{{ ocr.error }}</div>
<div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">图片只在本机识别成文字，只有识别出的文字（和原文）会发给模型。</div>`
};
/* 设置页「离线语音」卡（P18）：与 OCR 卡同构，只是讲的是录音那条链路。
   「记一笔」里点 🎤 就地录（多段识别 → 一次发送），系统分享的音频走同一条入队路径；
   两者都把 16k WAV 留在附件里，所以卡片上能给「↻ 重新识别语音」。 */
/* 下载状态：Java 的 SttEngine.Dl 序列化成 JSON，经 Go 的 /api/state 到 i.sttProgress。
   解析失败一律当 idle：进度条宁可不画，也不能让整张设置卡抛错。字段全部预算成字符串，
   模板里不出现函数调用（闸门⑮：数据变了视图必须动，而纯函数在模板里不参与依赖跟踪）。 */
const STT_DL0 = { state:'idle', pct:0, got:0, total:0, bytesPerSec:0, file:'', error:'', text:'' };
function mb(n){
  return n >= 1048576 ? (n / 1048576).toFixed(n >= 10485760 ? 0 : 1) + ' MB'
                       : Math.max(1, Math.round(n / 1024)) + ' KB'
}
function sttDl(raw){
  var d = Object.assign({}, STT_DL0);
  if(raw){ try{ Object.assign(d, JSON.parse(raw)) }catch{} }
  d.pctText = d.pct + '%'
  d.sizeText = d.total ? mb(d.got) + ' / ' + mb(d.total) : ''
  d.speedText = d.bytesPerSec ? mb(d.bytesPerSec) + '/s' : ''
  return d
}

export const SettingsSttCard = {
  name: 'SettingsSttCard',
  components: { Ico, KvRow, OcrReady },
  props: ['i'],
  setup(props){ const H = inject('H'); return { H, dl: computed(() => sttDl(props.i && props.i.sttProgress)) } },
  template: `
<kv-row k="引擎状态"><span class="m wide" :class="{ok: i.sttReady}"><ico :n="i.sttReady ? 'mic' : 'mic-slash'" cls="s"/>{{ i.sttReady ? '本机语音识别就绪' : (dl.text || '语音引擎启动中…') }}</span></kv-row><div v-if="dl.state==='downloading'||dl.state==='verifying'" class="stt-dl"><div class="stt-dl-track"><i class="stt-dl-fill" :style="{width: dl.pct+'%'}"/></div><div class="stt-dl-meta"><span>{{ dl.pctText }}</span><span v-if="dl.sizeText">{{ dl.sizeText }}</span><span v-if="dl.speedText">{{ dl.speedText }}</span><span class="stt-dl-file">{{ dl.file }}</span><button v-if="dl.state==='downloading'" class="stt-dl-btn" type="button" @click="H.sttCancel()">停止</button></div></div><div v-else-if="dl.state==='failed'" class="stt-dl stt-dl-fail"><span class="stt-dl-msg">{{ dl.error }}</span><button class="stt-dl-btn" type="button" @click="H.sttDownload()">重试</button></div><div v-else-if="dl.state==='idle'" class="stt-dl stt-dl-fail"><span class="stt-dl-msg">模型未下载（239 MB，仅首次）</span><button class="stt-dl-btn" type="button" @click="H.sttDownload()">下载</button></div><kv-row k="引擎信息">{{ i.sttInfo || H.S.sttInfo || 'sensevoice-small-int8 / sherpa-onnx' }}</kv-row><div v-if="dl.state==='ready'" style="display:flex;justify-content:flex-end;margin-top:var(--s2)"><button class="stt-dl-btn" type="button" @click="H.sttRedownload()">删除并重下</button></div><div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">语音只在本机识别成文字，只有识别出的文字（和原文）会发给模型。这份模型与键盘里的麦克风是同一个引擎同一份权重（导入一次两边都生效）。录音在「记一笔」里点 🎤，多段说完再一次性发送；音频原件留在附件里，单条笔记可「↻ 重新识别语音」。</div>`
};

/* 设置页本机模型：用户只需要选择模型文件夹并试运行。 */
export const SettingsLocalCard = {
  name: 'SettingsLocalCard',
  components: { KvRow },
  setup(){
    onMounted(loadLocal);
    const st = computed(() => local.status || {});
    const modelText = computed(() => {
      if (!local.status) return local.error ? '未能读取状态' : '正在读取…';
      return local.status.prepared ? (local.status.modelName || '已导入') : '尚未导入';
    });
    const importText = computed(() => {
      const s = local.importState;
      if (s?.state === 'picking') return '请在系统文件选择器中确认模型文件夹。';
      if (s?.state === 'copying' && s.total > 0) return `正在导入模型… ${Math.floor(s.done * 100 / s.total)}%`;
      if (s?.state === 'copying') return '正在导入模型…';
      if (s?.state === 'done') return '正在准备模型…';
      return '';
    });
    return { local, st, modelText, importText, testLocal, importModelFolder };
  },
  template: `
<kv-row k="本机模型">{{ modelText }}</kv-row>
<div class="fhint" v-if="!st.prepared">请进入 Download 内含模型文件的子文件夹，再点「使用此文件夹」。</div>
<div class="acts">
  <button class="btn pri" type="button" @click="importModelFolder()" :disabled="local.busy">{{ st.prepared ? '更换模型' : '选择模型文件夹' }}</button>
  <button class="btn" type="button" @click="testLocal()" :disabled="local.busy || !st.prepared || !st.available">测试本机回答</button>
</div>
<div class="body" role="status" v-if="local.busy">{{ importText || '正在处理…' }}</div>
<div class="body" role="status" v-if="local.error || st.error">{{ local.error || st.error }}</div>
<div class="body" role="status" v-if="local.test">{{ local.test }}</div>`
};
