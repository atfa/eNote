/* 知识库问答：只基于已整理资料与知识页回答，答案带来源编号。
   数据在 kbflow.js 的 KBASK；动作是 setup 里的方法，不经过 HOST_KEYS。
   闸门⑮ 组件名单：components: { EmptyState, Ico } */
import { Vue } from '../vue.js'
import { EmptyState } from '../components.js'
import { Ico } from '../components/leaf.js'
import { KB, KBASK, kbMarkdownBlocks } from '../kbflow.js'

const { computed, inject } = Vue

export const KBAskView = {
  name: 'KBAskView',
  components: { EmptyState, Ico },
  setup(){
    const H = inject('H');
    return {
      H,
      KB: computed(function(){ return KB }),
      a: computed(function(){ return KBASK }),
      blocks: computed(function(){ return kbMarkdownBlocks(KBASK.answer, '') })
    };
  },
  template: `
<div class="kbask">
  <div class="kbsearch">
    <span class="sico"><svg class="ic"><use href="#i-search"/></svg></span>
    <input id="kbAskQ" type="search" placeholder="问知识库里的内容" autocomplete="off" v-model="a.q" @keyup.enter="H.kbAskNow()">
  </div>
  <div class="kbsel-provider">
    <label class="kbsel-radio" v-if="KB.deepAvailable">
      <input type="radio" value="local" v-model="a.provider"><span>本机 {{ KB.localModelName }}</span>
    </label>
    <label class="kbsel-radio" v-if="KB.onlineAvailable">
      <input type="radio" value="online" v-model="a.provider"><span>在线 {{ KB.onlineModel }}</span>
    </label>
  </div>
  <div class="kbnotice" v-if="a.provider === 'online'">
    在线问答只发送本次检索到的资料片段，不会上传整个知识库。
  </div>
  <div class="errbox" v-if="a.error" id="kbAskErr">{{ a.error }}</div>
  <button class="btn" id="kbAskGo" @click="H.kbAskNow()" :disabled="a.busy || !a.q.trim()">
    <ico n="search" cls="s"/>{{ a.busy ? '正在回答' : '提问' }}
  </button>
  <div class="kbdoc-text kbdoc-blocks kbask-answer" v-if="a.answer" id="kbAskAnswer">
    <template v-for="(b, i) in blocks" :key="i">
      <h3 class="kbmd-h1" v-if="b.type === 'h1'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></h3>
      <h4 class="kbmd-h2" v-else-if="b.type === 'h2'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></h4>
      <h5 class="kbmd-h3" v-else-if="b.type === 'h3'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></h5>
      <div class="kbmd-li" v-else-if="b.type === 'li'"><span class="kbmd-dot">•</span><span><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></span></div>
      <blockquote class="kbmd-quote" v-else-if="b.type === 'quote'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></blockquote>
      <p class="kbmd-p" v-else><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></p>
    </template>
  </div>
  <div class="kbdoc-sources" v-if="(a.citations || []).length">
    <div class="kbdoc-subhead">来源</div>
    <button type="button" class="kbdoc-source" v-for="c in a.citations" :key="c.n" @click="H.kbOpenCitation({key: c.key, title: c.title, kind: c.kind, current: true})">
      <span class="kbdoc-source-title">[{{ c.n }}] {{ c.title }}</span>
      <span class="kbtag gh">{{ c.kind === 'wiki' ? '知识' : (c.kind === 'mail' ? '邮件' : '笔记') }}</span>
      <span class="kbdoc-source-more">打开</span>
    </button>
  </div>
  <empty-state v-if="!a.busy && !a.answer && !a.error" icon="search"
               title="基于资料回答" sub="答案只引用知识库里的内容，并标出来源编号"/>
</div>`
};

export default KBAskView;
