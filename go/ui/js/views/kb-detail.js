/* 知识详情：展示知识页正文与引用来源，或收录的原始资料文本，可回到笔记/邮件。
   数据在 kbflow.js 的 KBDOC；动作是 setup 里的方法，不经过 HOST_KEYS。
   闸门⑮ 组件名单：components: { EmptyState, Ico } */
import { Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { EmptyState } from '../components.js'
import { KBDOC, kbMarkdownBlocks } from '../kbflow.js'

const { computed, inject } = Vue

function kindText(kind){
  if (kind === 'mail') return '邮件';
  if (kind === 'wiki') return '知识页';
  if (kind === 'history') return '历史来源';
  return '笔记';
}

export const KBDetailView = {
  name: 'KBDetailView',
  components: { EmptyState, Ico },
  setup(){
    const H = inject('H');
    return {
      H,
      d: computed(function(){ return KBDOC }),
      blocks: computed(function(){ return kbMarkdownBlocks(KBDOC.text, KBDOC.title) }),
      kindText
    };
  },
  template: `
<div class="kbdoc" v-if="!d.error">
  <div class="kbdoc-head">
    <h2 class="kbdoc-title" id="kbDocTitle">{{ d.title }}</h2>
    <div class="kbdoc-meta">
      <span class="kbtag">{{ kindText(d.kind) }}</span>
      <span v-if="d.subtitle">{{ d.subtitle }}</span>
      <span v-if="d.chars">{{ d.chars }} 字</span>
    </div>
  </div>
  <div class="kbdoc-text kbdoc-blocks" id="kbDocText" v-if="d.isWiki">
    <template v-for="(b, i) in blocks" :key="i">
      <h3 class="kbmd-h1" v-if="b.type === 'h1'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></h3>
      <h4 class="kbmd-h2" v-else-if="b.type === 'h2'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></h4>
      <h5 class="kbmd-h3" v-else-if="b.type === 'h3'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></h5>
      <div class="kbmd-li" v-else-if="b.type === 'li'"><span class="kbmd-dot">•</span><span><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></span></div>
      <blockquote class="kbmd-quote" v-else-if="b.type === 'quote'"><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></blockquote>
      <p class="kbmd-p" v-else><span v-for="(g, j) in b.segs" :key="j" :class="{b: g.b}">{{ g.t }}</span></p>
    </template>
  </div>
  <div class="kbdoc-text" id="kbDocText" v-else>{{ d.text }}</div>

  <div class="kbdoc-sources" v-if="d.isWiki && (d.sources || []).length">
    <div class="kbdoc-subhead">引用来源</div>
    <button type="button" class="kbdoc-source" v-for="s in d.sources" :key="s.path" @click="H.kbOpenCitation(s)">
      <span class="kbdoc-source-title">{{ s.title }}</span>
      <span class="kbtag gh">{{ kindText(s.kind) }}</span>
      <span class="kbdoc-source-more" v-if="s.current">打开</span>
    </button>
  </div>

  <div class="kbdoc-sources" v-if="d.isWiki && (d.history || []).length">
    <div class="kbdoc-subhead">历史版本</div>
    <button type="button" class="kbdoc-source" v-for="h in d.history" :key="h.path" @click="H.kbOpenHistory(h.path)">
      <span class="kbdoc-source-title">{{ h.at }}</span>
      <span class="kbtag gh">{{ h.chars }} 字</span>
      <span class="kbdoc-source-more">查看</span>
    </button>
  </div>

  <div class="kbdoc-sources" v-if="d.isWiki && (d.links || []).length">
    <div class="kbdoc-subhead">关联主题</div>
    <div class="kbdoc-links">
      <button type="button" class="kbtag kbchip" v-for="l in d.links" :key="l.target" @click="H.kbOpenArticleTarget(l.path || l.target)">{{ l.label || l.target }}</button>
    </div>
  </div>

  <div class="kbdoc-foot" v-if="!d.isWiki">
    <button class="btn" id="kbDocSource" @click="H.kbOpenSource()">
      <ico n="share" cls="s"/>{{ d.kind === 'mail' ? '打开原邮件' : '打开原笔记' }}
    </button>
  </div>
</div>
<empty-state v-else icon="warn-tri" title="读取失败" :sub="d.error"/>
`
};

export default KBDetailView;
