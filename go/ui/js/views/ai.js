/* 设置 · 引擎与模型（四模块重排，2026-12-12）：大语言模型（在线三家 ＋ 本机模型）、
   语音模型、文字识别（OCR）三张卡。从 views/settings.js 的「模型与引擎 / 本地 OCR」
   两组整体搬来，内容不变，只重新分组。它开在第二层弹层（subSheetVue），没有子层标题栏，
   所以分组头（.pgroup）就是这里的导航。

   契约同其余 view：模块状态一律 computed()；模板插值单 {{ }}；H.xxx 须进 setup 返回
   （闸门⑮）；输入框 :value.attr 单向绑定 SFORM。

   闸门⑮ 组件名单：
   components: { Ico, KvRow, SettingsOcrCard, SettingsSttCard, SettingsLocalCard } */
import { Vue } from '../vue.js'
import { Ico, KvRow } from '../components/leaf.js'
import { SettingsOcrCard, SettingsSttCard, SettingsLocalCard } from '../components/blocks.js'
import {
  oa, openAILogin, openAILogout, pasteOpenAI, loadModels, setProvider, setChatGPTModel,
  wb, workBuddyLogin, workBuddyLogout, openAIMount, openAIUnmount
} from '../openaiflow.js'

const { computed, inject, onMounted, onUnmounted } = Vue

export const AiSettingsView = {
  name: 'AiSettingsView',
  components: { Ico, KvRow, SettingsOcrCard, SettingsSttCard, SettingsLocalCard },
  setup(){
    const H = inject('H');
    onMounted(openAIMount);
    onUnmounted(openAIUnmount);
    return {
      H,
      s: computed(() => ({ ...H.S.settings })),
      /* 六个输入框绑 SFORM（app.js 的表单盒子），单向 :value.attr + @input 回写。 */
      f: computed(() => H.SFORM || { baseUrl:'', apiKey:'', model:'', timeoutS:90, maxTokens:2048, temperature:0.2 }),
      oa, openAILogin, openAILogout, pasteOpenAI, loadModels, setProvider, setChatGPTModel,
      wb, workBuddyLogin, workBuddyLogout,
      i: computed(() => ({ ...H.S.info })),
      aiSwCls: computed(() => `sw${H.S.settings.useAI ? ' on' : ''}`),
      /* 「测试连接」的结果：连接中 = spin + 文本，结果 = 一行结论 + <br> + 回复/错误原文。 */
      llmBusy: computed(() => !!(H.llmTest && H.llmTest.busy)),
      llmLine: computed(() => { var t = H.llmTest; if(!t || t.busy) return '';
        return t.ok ? `✅ 成功（${t.ms}ms，HTTP ${t.httpCode}）`
                    : `❌ 失败（${t.ms || 0}ms）` }),
      llmBody: computed(() => { var t = H.llmTest; if(!t || t.busy) return '';
        return t.ok ? t.reply : (t.error || '') }),
      provider: computed(() => H.S.settings.provider || 'api'),
      chatGPTModel: computed(() => oa.models.find(m => m.slug === H.S.settings.chatGPTModel)?.slug || '')
    }
  },
  template: `
<div class="pgroup">大语言模型</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)"><div><b>启用 AI 解析</b><div class="fhint">关闭后只保存原文</div></div>
  <van-switch :class="aiSwCls" :model-value="s.useAI" @update:model-value="H.toggleAI"/></div>
  <div class="seg" aria-label="模型提供方">
    <button :class="provider==='chatgpt'?'on':''" :disabled="oa.saving" @click="setProvider('chatgpt')">ChatGPT 套餐</button>
    <button :class="provider==='workbuddy'?'on':''" :disabled="oa.saving" @click="setProvider('workbuddy')">WorkBuddy</button>
    <button :class="provider==='api'?'on':''" :disabled="oa.saving" @click="setProvider('api')">API Key</button>
    <button :class="provider==='local'?'on':''" :disabled="oa.saving" @click="setProvider('local')">本机模型</button>
  </div>
  <template v-if="provider==='local'">
    <div class="fhint">笔记在这台设备上解析，无需联网或 API Key；键盘的离线润色也共用这份模型。</div>
    <settings-local-card/>
  </template>
  <template v-else-if="provider==='chatgpt'">
    <div class="fhint">在浏览器授权后，eNote 会将模型请求发送给 OpenAI，并计入你的 ChatGPT 套餐用量。</div>
    <div class="kv" role="status"><span>连接状态</span><span>{{ oa.status?.pending ? '等待浏览器授权…' : oa.status?.authorized ? '已授权使用套餐' : oa.status?.connected ? '已登录，套餐未授权' : '未连接' }}</span></div>
    <div class="kv" v-if="oa.status?.account"><span>账号</span><span>{{ oa.status.account }}</span></div>
    <div class="acts">
      <button class="btn pri" @click="openAILogin" :disabled="oa.busy || oa.modelBusy">{{ oa.status?.connected || oa.status?.pending ? '重新连接 ChatGPT' : '使用 ChatGPT 登录' }}</button>
      <button class="btn" v-if="oa.status?.connected || oa.status?.pending" @click="openAILogout" :disabled="oa.busy">{{ oa.status.connected ? '断开连接' : '取消登录' }}</button>
      <button class="btn gh" v-if="oa.status?.authorized && !oa.status.pending" @click="loadModels" :disabled="oa.modelBusy">{{ oa.modelBusy ? '正在读取…' : '刷新模型' }}</button>
    </div>
    <details v-if="oa.status?.pending">
      <summary>浏览器无法返回 eNote？</summary>
      <div class="fhint">授权后，如果浏览器无法打开 127.0.0.1，请复制地址栏中的完整地址，返回这里粘贴。地址含一次性授权码，请只粘贴到这里。</div>
      <form @submit.prevent="pasteOpenAI()" autocomplete="off">
        <input v-model="oa.callbackURL" type="password" maxlength="8192" aria-label="本机回调地址" placeholder="http://127.0.0.1:…/auth/callback" spellcheck="false" :disabled="oa.busy">
        <div class="acts"><button type="submit" class="btn" :disabled="oa.busy || !oa.callbackURL.trim()">完成登录</button></div>
      </form>
    </details>
    <div v-if="oa.status?.error" class="body" role="status">{{ oa.status.error }}</div>
    <label for="sChatGPTModel" v-if="oa.status?.authorized">ChatGPT 模型</label>
    <select v-if="oa.status?.authorized" id="sChatGPTModel" :value="chatGPTModel" :disabled="oa.saving || oa.modelBusy || !oa.models.length" @change="setChatGPTModel($event.target.value)">
      <option value="">{{ oa.models.length ? '选择模型' : '没有可用模型' }}</option>
      <option v-for="m in oa.models" :key="m.slug" :value="m.slug">{{ m.display_name }}</option>
    </select>
    <div class="acts"><button class="btn" @click="H.testLLM()" :disabled="!oa.status?.authorized || !chatGPTModel || oa.saving || llmBusy">测试连接</button></div>
  </template>
  <template v-else-if="provider==='workbuddy'">
    <div class="fhint">目前只支持国内个人账号。请在系统浏览器里登录，完成后返回 eNote。启用 AI 解析后，笔记文本会发送给腾讯 WorkBuddy。</div>
    <div class="kv" role="status"><span>连接状态</span><span>{{ wb.status?.pending ? '等待浏览器授权…' : wb.status?.connected ? '已连接' : '未连接' }}</span></div>
    <div class="kv" v-if="wb.status?.account"><span>账号</span><span>{{ wb.status.account }}</span></div>
    <div class="kv" v-if="wb.status?.connected"><span>模型</span><span>{{ wb.status.model }}</span></div>
    <div class="acts">
      <button class="btn pri" @click="workBuddyLogin" :disabled="wb.busy || wb.status?.pending">{{ wb.status?.connected ? '重新登录' : '使用 WorkBuddy 登录' }}</button>
      <button class="btn" v-if="wb.status?.connected || wb.status?.pending" @click="workBuddyLogout" :disabled="wb.status?.pending || wb.busy">{{ wb.status?.pending ? '取消登录' : '断开连接' }}</button>
      <button class="btn" @click="H.testLLM()" :disabled="!wb.status?.connected || wb.status?.pending || wb.busy || oa.saving || llmBusy">测试连接</button>
    </div>
    <div v-if="wb.error || wb.status?.error" class="body" role="status">{{ wb.error || wb.status?.error }}</div>
  </template>
  <template v-else>
  <label>API Base URL（OpenAI 兼容）</label><input id="sUrl" :value.attr="f.baseUrl" @input="H.formInput('baseUrl', $event.target.value)" placeholder="https://your-server:8080/v1">
  <label>API Key</label><input id="sKey" :value.attr="f.apiKey" @input="H.formInput('apiKey', $event.target.value)" placeholder="sk-...">
  <div class="fhint">明文存在本机 app 私有目录（别的 app 读不到），这里显示的就是已保存的 key，换 key 直接改这一栏</div>
  <label>模型名</label><input id="sModel" :value.attr="f.model" @input="H.formInput('model', $event.target.value)">
  <div class="grid2"><div><label>超时（秒）</label><input id="sTimeout" :value.attr="f.timeoutS" @input="H.formInput('timeoutS', $event.target.value)"></div><div><label>最大 tokens</label><input id="sMax" :value.attr="f.maxTokens" @input="H.formInput('maxTokens', $event.target.value)"></div></div>
  <label>温度 temperature</label><input id="sTemp" :value.attr="f.temperature" @input="H.formInput('temperature', $event.target.value)">
  <div class="acts"><button class="btn pri" @click="H.saveSettings()">保存</button><button class="btn" @click="H.testLLM()">测试连接</button></div>
  </template>
  <div v-if="oa.error" class="body" role="status">{{ oa.error }}</div>
  <div id="llmOut"><div class="body" v-if="llmBusy"><span class="spin"></span> 连接中…</div><div class="body" v-else-if="llmLine" style="margin-top:var(--s2)">{{ llmLine }}<br>{{ llmBody }}</div></div>
</div>
<div class="pgroup">语音模型</div>
<div class="card"><settings-stt-card :i="i"/></div>
<div class="pgroup">文字识别</div>
<div class="card"><settings-ocr-card :i="i"/></div>`
};

export default AiSettingsView;