/* 知识关联：把知识页之间的 wikilink 和知识页→资料来源的关系摊平成可读列表。
   数据在 kbflow.js 的 KBGRAPH；动作是 setup 里的方法，不经过 HOST_KEYS。
   闸门⑮ 组件名单：components: { EmptyState, Ico } */
import { Vue } from '../vue.js'
import { EmptyState } from '../components.js'
import { Ico } from '../components/leaf.js'
import { KBGRAPH, kbGraphRows } from '../kbflow.js'

const { computed, inject } = Vue

export const KBGraphView = {
  name: 'KBGraphView',
  components: { EmptyState, Ico },
  setup(){
    const H = inject('H');
    return {
      H,
      g: computed(function(){ return KBGRAPH }),
      rows: computed(function(){ return kbGraphRows() })
    };
  },
  template: `
<div class="kbsel">
  <div class="errbox" v-if="g.error">{{ g.error }}</div>
  <div class="kbsec-note" v-if="g.loading">正在读取关联…</div>
  <empty-state v-if="!g.loading && !g.error && !rows.length" icon="book"
               title="还没有关联" sub="生成知识页后，主题之间的链接和来源关系会显示在这里"/>
  <div class="kbgraphrow" v-for="(r, i) in rows" :key="i">
    <span class="kbgraphfrom">{{ r.from }}</span>
    <span class="kbgraphkind">{{ r.kind }}</span>
    <span class="kbgraphto">{{ r.to }}</span>
  </div>
</div>`
};

export default KBGraphView;
