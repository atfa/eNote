/* 手动选择资料：笔记与邮件都在这里勾选，整理是后台任务，开始后回到知识库页看进度。
   数据在 kbflow.js 的 KBSEL；动作是 setup 里的方法，不经过 HOST_KEYS。
   闸门⑮ 组件名单：components: { EmptyState, Ico } */
import { Vue } from '../vue.js'
import { EmptyState } from '../components.js'
import { Ico } from '../components/leaf.js'
import { KB, KBSEL, kbPickedCount } from '../kbflow.js'

const { computed, inject } = Vue

export const KBSelectView = {
  name: 'KBSelectView',
  components: { EmptyState, Ico },
  setup(){
    const H = inject('H');
    const pickedCount = computed(function(){ return kbPickedCount() });
    const filtered = computed(function(){
      return (KBSEL.items || []).filter(function(it){ return KBSEL.kind === 'all' || it.kind === KBSEL.kind });
    });
    const allPicked = computed(function(){
      return filtered.value.length > 0 && filtered.value.every(function(it){ return !!KBSEL.picked[it.key] });
    });
    const notes = computed(function(){ return (KBSEL.items || []).filter(function(it){ return it.kind === 'note' }).length });
    const mails = computed(function(){ return (KBSEL.items || []).filter(function(it){ return it.kind === 'mail' }).length });
    return {
      H, KB, KBSEL, pickedCount, allPicked, filtered, notes, mails,
      kindText: function(kind){ return kind === 'mail' ? '邮件' : '笔记' }
    };
  },
  template: `
<div class="kbsel">
  <div class="kbsearch">
    <span class="sico"><svg class="ic"><use href="#i-search"/></svg></span>
    <input id="kbSelQ" type="search" placeholder="搜索笔记或邮件" autocomplete="off" v-model="KBSEL.q" @input="H.kbSelectQuery()">
    <button class="sclr" v-show="KBSEL.q" aria-label="清除" @click="KBSEL.q=''; H.kbSelectQuery()"><svg class="ic s"><use href="#i-x"/></svg></button>
  </div>

  <div class="kbfilter">
    <button class="chip" :class="{on: KBSEL.kind === 'all'}" id="kbKindAll" @click="KBSEL.kind = 'all'">全部</button>
    <button class="chip" :class="{on: KBSEL.kind === 'note'}" id="kbKindNote" @click="KBSEL.kind = 'note'">笔记 {{ notes }}</button>
    <button class="chip" :class="{on: KBSEL.kind === 'mail'}" id="kbKindMail" @click="KBSEL.kind = 'mail'">邮件 {{ mails }}</button>
    <span class="kbsec-note">已选 {{ pickedCount }} 份</span>
  </div>
  <div class="kbsel-bar">
    <button class="btn sm gh" id="kbSelAll" @click="H.kbPickAll(KBSEL.kind)">
      {{ allPicked ? '取消全选' : '全选' }}
    </button>
    <button class="btn sm gh" id="kbSelReload" @click="H.kbSelectLoad()" :disabled="KBSEL.loading">刷新列表</button>
  </div>

  <div class="errbox" v-if="KBSEL.error" id="kbSelErr">{{ KBSEL.error }}</div>
  <div class="kbnotice" v-if="KB.job.state === 'running'">当前有一次整理正在进行，完成后再开始新的整理。</div>
  <empty-state v-if="KBSEL.loaded && !KBSEL.items.length" icon="db"
               title="没有可整理的资料" sub="先保存笔记，或在邮件页收取邮件"/>

  <button type="button" class="kbselrow" v-for="it in filtered" :key="it.key"
          :class="{on: !!KBSEL.picked[it.key]}" @click="H.kbToggle(it)" :data-key="it.key">
    <span class="kbck" :class="{on: !!KBSEL.picked[it.key]}"><svg class="ic s"><use href="#i-check"/></svg></span>
    <span class="kbsel-main">
      <span class="kbrow-top">
        <span class="kbrow-title">{{ it.title }}</span>
        <span class="kbtag">{{ kindText(it.kind) }}</span>
        <span class="kbtag ok" v-if="it.indexed">已收录</span>
        <span class="kbtag gh" v-if="it.tier >= 3">已生成</span>
        <span class="kbtag bad" v-if="it.status === 'error'">上次失败</span>
      </span>
      <span class="kbrow-snip">{{ it.subtitle }}</span>
      <span class="kbsel-meta">
        <span class="chip" v-if="it.hasOcr">OCR 原文</span>
        <span class="chip" v-if="it.hasVoice">语音原文</span>
        <span class="chip" v-if="it.noteId">已存笔记</span>
        <span class="kbsec-note" v-if="it.chars">{{ it.chars }} 字</span>
      </span>
    </span>
  </button>

  <div class="kbsel-foot">
    <label class="kbsel-deep" v-if="KB.deepAvailable || KB.onlineAvailable">
      <input type="checkbox" v-model="KBSEL.deep">
      <span>生成知识页（调用模型写中文知识，耗时较长）</span>
    </label>
    <div class="kbsel-deep" v-else>还没有可用模型，只能建立检索索引。</div>
    <div class="kbsel-provider" v-if="KBSEL.deep">
      <label class="kbsel-radio" v-if="KB.deepAvailable">
        <input type="radio" value="local" v-model="KBSEL.provider">
        <span>本机 {{ KB.localModelName }}</span>
      </label>
      <label class="kbsel-radio" v-if="KB.onlineAvailable">
        <input type="radio" value="online" v-model="KBSEL.provider">
        <span>在线 {{ KB.onlineModel }}</span>
      </label>
    </div>
    <label class="kbsel-deep" v-if="KBSEL.deep">
      <input type="checkbox" v-model="KBSEL.force">
      <span>覆盖人工编辑过的知识页</span>
    </label>
    <div class="kbnotice" v-if="KBSEL.deep && KBSEL.provider === 'online'">
      在线生成会把本次勾选的资料正文发送给已配置的在线模型；不会处理未勾选的资料。
    </div>
    <button class="btn" id="kbSelStart" @click="H.kbOrganizeAndClose()"
            :disabled="KBSEL.busy || !pickedCount || KB.job.state === 'running'">
      <ico n="sparkle" cls="s"/>{{ KBSEL.busy ? '正在提交' : (KBSEL.deep ? '开始生成' : '开始整理') }}
    </button>
  </div>
</div>`
};

export default KBSelectView;
