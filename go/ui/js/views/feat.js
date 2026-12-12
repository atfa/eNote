/* 设置 · 功能（四模块重排，2026-12-12）：业务层的入口页。下设两个子模块——笔记与
   输入法，各自的设置在自己的第二层弹层里（笔记 → featnote；输入法 → 现有的 ime 弹层
   与键盘原生设置页）。新模块 = 这里加一行 + 注册一个 view，其余结构不动。

   闸门⑮ 组件名单：
   components: { StatsLi } */
import { Vue } from '../vue.js'
import { StatsLi } from '../components/blocks.js'

const { computed, inject } = Vue

export const FeatSheetView = {
  name: 'FeatSheetView',
  components: { StatsLi },
  setup(){
    const H = inject('H');
    /* 输入法行的副标题：开关与默认键盘的即时状态（computed 才会被追踪，闸门要求）。 */
    const imeSub = computed(() => {
      if (!H.imeOn()) return '未开启 · 点这里开启';
      return H.imeSelected() ? '系统默认键盘 · 键位词典手势修理润色在键盘设置页'
                             : '已开启未设默认 · 点这里设为默认键盘';
    });
    return { H, imeSub };
  },
  template: `
<div class="pgroup">通用</div>
<div class="card mine-actions">
  <stats-li icon="sun" title="主题与外观" sub="亮色 / 暗色 / 跟随系统 · 整个 app 共用" @go="H.generalSheet()"/>
</div>
<div class="pgroup">笔记</div>
<div class="card mine-actions">
  <stats-li icon="note" title="笔记设置" sub="提醒 · 采集 · 截图 · 备份" @go="H.featNoteSheet()"/>
</div>
<div class="pgroup">输入法</div>
<div class="card mine-actions">
  <stats-li icon="keyboard" title="输入法设置" :sub="imeSub" @go="H.imeSheet()"/>
</div>`
};

export default FeatSheetView;