/* 我的页（S3 步骤 10；P19 改版）。这一页叫「我的」，所以它只干两件事：
   上半是身份（logo + 一句话 + 右上角齿轮），下半是统计（六格 + 近 7 天柱状图 +
   笔记状态 + 常见标签）。设置类（应用设置 / 截图捕获 / 备份与数据）与状态类
   （运行详情 / 日志 / AI 调用记录）全部搬进设置弹层（views/settings.js），入口是 hero
   右上角那颗齿轮 —— 原来它们占满整页，统计反而藏在一个折叠块里。

   写在这里省得再踩的坑：
   1) 读模块状态一律 computed()：ST 是 {v:} 容器，statsNow() 整包赋值 → 读它的 computed
      失效重算，数字不会停在首屏那份。
   2) 模板里用原始值 + {{ }}，不要再 esc（Vue 的插值是 textContent，传 esc(x) 会双重转义）。
   3) 一个元素里只放一个 {{ }}：两个插值 = 两个文本节点，「#」+「tag」+「 · 」+「3」
      拼出来丢空格就是因为这个。
   4) 模板里用 H.xxx 的组件必须在 setup() 返回里暴露 H（闸门⑮ 强制）。
   5) class 用拼接而不是「静态 class + 对象语法」：Vue 合并 class 的顺序与字符串拼接
      不同，DOM 里比的是 class 属性字符串。

   哪些块走 v-html、哪些块写进模板（步骤 16b 之后）：
   - 全部写进模板。hero、笔记状态卡是 components/blocks.js 里的真组件，图标是
     components/leaf.js 的 <ico>；本文件 v-html 已清零。
   - 常见标签的 chip 写进模板，插值的切分与遗留字符串的拼接一一对应：遗留的「#」+tag+「 · 」+n
     是四个节点，模板里写成一个插值就只剩一个节点（「#a · 3」 vs 「#a·3」）。

   闸门⑮ 每个文件只取第一处 components 注册表当整份文件的名单，所以全量名单写在下面这行：
   components: { StatsStat, StatsChart, StatsHero, StatsNotesCard, Ico } */
import { Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { StatsHero, StatsNotesCard } from '../components/blocks.js'

const { computed, inject } = Vue

/* 一个数字格子。遗留字符串：
   <div class="stat hot enter" style="--i:3"><div class="si">ic('alert')</div><b>2</b>
   <span>已逾期</span></div>
   enter 类由 enterCls('s'+label) 决定（只给第一次出现的卡片）；两条路径调同一个
   statCls，所以同一次绘制里结果一致。VDIFF 夹具会在两条路径各自开跑前调一次
   __enote.clearSeen()，否则「谁先画谁拿到 enter」会让两边差一个类（见 test.sh
   vdiff_tab 的注释）。 */
export const StatsStat = {
  name: 'StatsStat',
  components: { Ico },
  props: ['i', 'v', 'label', 'icon', 'hot'],
  setup(props){
    const H = inject('H');
    return { H, cls: computed(() => H.statCls(props.hot, props.label)) }
  },
  template: `
  <div :class="cls" :style="'--i:'+i">
    <div class="si"><ico :n="icon"/></div><b>{{ v }}</b><span>{{ label }}</span>
  </div>`
};

/* 近 7 天双柱图。遗留 chartHTML(days) 的算法：先取所有柱子的最大值，再按 76px 归一，
   最低 2px；每根柱子的入场动画按列号错开 40ms（完成柱再晚 60ms）。
   style 属性两条路径写法不同（字符串 vs el.style），VDIFF 的 norm() 用浏览器自己的
   cssText 归一，所以这里只要求「语义相同」。 */
export const StatsChart = {
  name: 'StatsChart',
  props: ['days'],
  setup(props){
    const H = inject('H');
    return {
      H,
      cols: computed(function(){
        var ds = props.days || [], mx = 1;
        ds.forEach(function(d){ mx = Math.max(mx, d.notes, d.done) });
        return ds.map(function(d, k){
          return {
            day: d.day, label: d.label, notes: d.notes, done: d.done, k: k,
            nh: Math.max(2, Math.round(d.notes / mx * 76)),
            dh: Math.max(2, Math.round(d.done / mx * 76))
          };
        });
      })
    }
  },
  template: `
  <div class="chart">
    <div class="col" v-for="c in cols" :key="c.day" :title="c.day+'：'+c.notes+' 条笔记 / '+c.done+' 条完成'">
      <div class="bars">
        <div class="bar n" :style="'height:'+c.nh+'px;animation-delay:'+(c.k*40)+'ms'"></div>
        <div class="bar d" :style="'height:'+c.dh+'px;animation-delay:'+(c.k*40+60)+'ms'"></div>
      </div>
      <div class="lb">{{ c.label }}</div>
    </div>
  </div>`
};

/* 我的页功能入口行（<stats-li>）P19 搬进了 components/blocks.js：设置类入口现在住在
   设置弹层，两个视图共用。 */

export const StatsView = {
  name: 'StatsView',
  // 注册表用简写形式（键 = 组件名）：闸门⑮ 的 components: 检查就是按这个形状扫的，
  // 写成 'stats-stat': StatsStat 会被它当成没注册（Vue 两种都认，闸门只认一种）。
  components: { StatsStat, StatsChart, StatsHero, StatsNotesCard },
  setup(){
    const H = inject('H');
    return {
      H,
      st: computed(() => H.ST),
      stErr: computed(() => H.stErr),
      // 六格：值/图标/热态都从 ST 现算，顺序与遗留 renderMine() 逐字一致
      tiles: computed(function(){
        var s = H.ST;
        if(!s) return [];
        return [
          { i: 0, v: s.notes.total, label: '笔记', icon: 'note' },
          { i: 1, v: s.todos.total, label: '待办', icon: 'check-square' },
          { i: 2, v: s.todos.open, label: '未完成', icon: 'clock' },
          { i: 3, v: s.todos.overdue, label: '已逾期', icon: 'alert', hot: 1 },
          { i: 4, v: s.attach.count || 0, label: '附件', icon: 'clip' },
          { i: 5, v: s.ai.calls || 0, label: 'AI 调用', icon: 'sparkle' }
        ];
      }),
      tags: computed(() => (H.ST && H.ST.tags) || [])
    }
  },
  template: `
<stats-hero/>
<section>
  <h2 class="mine-heading">数据统计</h2>
  <template v-if="!st">
    <div class="card" v-if="stErr"><div class="errbox">{{ stErr }} ·
      <button class="btn sm gh" @click="H.statsNow()">立即重试</button></div></div>
    <div class="card" v-else><van-skeleton class="skel" :row="2" :row-width="['100%','45%']" :title="false" :animate="false"/></div>
  </template>
  <template v-else>
    <div class="statgrid">
      <stats-stat v-for="t in tiles" :key="t.label" :i="t.i" :v="t.v" :label="t.label" :icon="t.icon" :hot="t.hot"/>
    </div>
    <div class="card"><h2>近 7 天</h2>
      <stats-chart :days="st.days"/>
      <div class="legend"><span><i style="background:var(--acc)"></i>新增笔记</span><span><i style="background:var(--acc2)"></i>完成待办</span></div>
    </div>
    <div class="card"><stats-notes-card :st="st"/></div>
    <div class="card" v-if="tags.length"><h2>常见标签</h2><div class="tagrow"><span class="chip tag" v-for="t in tags" :key="t.tag">#{{ t.tag }} · {{ t.n }}</span></div></div>
  </template>
</section>`
};

export default StatsView;
