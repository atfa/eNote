/* 知识库页：概览、列表、搜索、整理入口与后台进度。
   数据在 kbflow.js，模板只读盒子；动作是 setup 里的方法，不经过 HOST_KEYS。
   闸门⑮ 组件名单：components: { EmptyState, Ico } */
import { Vue } from '../vue.js'
import { EmptyState } from '../components.js'
import { Ico } from '../components/leaf.js'
import { KB, KBSEL, kbJobLine, kbJobPct } from '../kbflow.js'

const { computed, inject } = Vue

function kindText(kind){
  return kind === 'mail' ? '邮件' : '笔记';
}

export const KBView = {
  name: 'KBView',
  components: { EmptyState, Ico },
  setup(){
    const H = inject('H');
    return {
      H, KB, KBSEL, kindText,
      jobLine: computed(function(){ return kbJobLine() }),
      jobPct: computed(function(){ return kbJobPct() }),
      searching: computed(function(){ return !!String(KB.q || '').trim() }),
      sourceCount: computed(function(){ return (KB.sources || []).length })
    };
  },
  template: `
<div class="kbpage">
  <div class="kbhero">
    <div class="kbstats">
      <div class="kbstat"><b>{{ KB.total }}</b><span>资料</span></div>
      <div class="kbstat"><b>{{ KB.notes }}</b><span>笔记</span></div>
      <div class="kbstat"><b>{{ KB.mails }}</b><span>邮件</span></div>
    </div>
    <div class="kbhero-line">
      <span v-if="KB.engine">索引 {{ KB.engine.entries }} 条 · 待处理 {{ KB.engine.pending }}</span>
      <span v-else>{{ KB.loaded ? '知识库已就绪' : '正在读取知识库' }}</span>
    </div>
    <div class="kbacts">
      <button class="btn sm" id="kbOrganize" @click="H.kbSelectSheet()" :disabled="KB.job.state === 'running'">
        <ico n="sparkle" cls="s"/>整理资料
      </button>
      <button class="btn sm gh" id="kbRefresh" @click="H.kbRefresh()" :disabled="KB.loading || KB.job.state === 'running'">
        <ico n="refresh" cls="s"/>刷新
      </button>
    </div>
  </div>

  <div class="errbox" v-if="KB.error || KB.openError" id="kbErr">{{ KB.error || KB.openError }}</div>
  <div class="errbox" v-if="KB.engineError" id="kbEngineErr">{{ KB.engineError }}</div>

  <div class="kbjob" v-if="KB.job.state === 'running' || KB.job.state === 'error' || KB.job.state === 'done'" id="kbJob">
    <div class="kbjob-top">
      <span class="kbjob-line">{{ jobLine }}</span>
      <span class="kbjob-pct" v-if="KB.job.state === 'running'">{{ jobPct }}%</span>
    </div>
    <div class="kbjob-bar" v-if="KB.job.state === 'running'"><i :style="{width: jobPct + '%'}"></i></div>
    <div class="kbjob-sub" v-if="KB.job.state === 'done'">
      新增 {{ KB.job.saved }} · 已是最新 {{ KB.job.skipped }} · 失败 {{ KB.job.failed }}
    </div>
  </div>

  <div class="kbsearch">
    <span class="sico"><svg class="ic"><use href="#i-search"/></svg></span>
    <input id="kbQ" type="search" placeholder="搜索知识库" autocomplete="off" v-model="KB.q" @input="H.kbQueryInput()">
    <button class="sclr" v-show="KB.q" aria-label="清除" @click="KB.q=''; H.kbQueryNow()"><svg class="ic s"><use href="#i-x"/></svg></button>
  </div>

  <div class="kbsec" v-if="searching">
    <div class="kbsec-head"><span>搜索结果</span><span class="kbsec-note" v-if="KB.searching">搜索中…</span></div>
    <div class="errbox" v-if="KB.searchError">{{ KB.searchError }}</div>
    <empty-state v-if="!KB.searching && !KB.searchError && !KB.results.length" icon="search"
                 title="没有找到相关知识" sub="换一个关键词，或先整理更多资料"/>
    <button type="button" class="kbrow" v-for="r in KB.results" :key="r.key" @click="H.kbOpenDocView(r.key)" :data-key="r.key">
      <span class="kbrow-main">
        <span class="kbrow-top"><span class="kbrow-title">{{ r.title }}</span><span class="kbtag">{{ kindText(r.kind) }}</span></span>
        <span class="kbrow-snip">{{ r.snippet }}</span>
      </span>
    </button>
  </div>

  <div class="kbsec" v-else>
    <div class="kbsec-head"><span>已整理资料</span><span class="kbsec-note">{{ sourceCount }} 份</span></div>
    <empty-state v-if="KB.loaded && !sourceCount" icon="db" title="知识库还是空的"
                 sub="点「整理资料」，从笔记或邮件里手动选择要收录的内容"/>
    <button type="button" class="kbrow" v-for="s in KB.sources" :key="s.key" @click="H.kbOpenDocView(s.key)" :data-key="s.key">
      <span class="kbrow-main">
        <span class="kbrow-top"><span class="kbrow-title">{{ s.title }}</span><span class="kbtag">{{ kindText(s.kind) }}</span></span>
        <span class="kbrow-snip">{{ s.subtitle }}</span>
      </span>
      <ico n="chev" cls="s kbrow-chev"/>
    </button>
  </div>
</div>`
};

export default KBView;
