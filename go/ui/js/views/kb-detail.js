/* 知识详情：展示收录的原始资料文本与来源，可回到对应笔记或邮件。
   数据在 kbflow.js 的 KBDOC；动作是 setup 里的方法，不经过 HOST_KEYS。
   闸门⑮ 组件名单：components: { EmptyState, Ico } */
import { Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { EmptyState } from '../components.js'
import { KBDOC } from '../kbflow.js'

const { computed, inject } = Vue

export const KBDetailView = {
  name: 'KBDetailView',
  components: { EmptyState, Ico },
  setup(){
    const H = inject('H');
    return {
      H,
      d: computed(function(){ return KBDOC }),
      kindText: function(kind){ return kind === 'mail' ? '邮件' : '笔记' }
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
  <div class="kbdoc-text" id="kbDocText">{{ d.text }}</div>
  <div class="kbdoc-foot">
    <button class="btn" id="kbDocSource" @click="H.kbOpenSource()">
      <ico n="share" cls="s"/>{{ d.kind === 'mail' ? '打开原邮件' : '打开原笔记' }}
    </button>
  </div>
</div>
<empty-state v-else icon="warn-tri" title="读取失败" :sub="d.error"/>
`
};

export default KBDetailView;
