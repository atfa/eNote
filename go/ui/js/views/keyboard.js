/* 设置 · 键盘设置（新，重建中）。
   逐项迁移用：旧的原生键盘设置页（io.github.atfa.lazytype.SettingsActivity）原样保留，
   这个新入口一项一项重建，每迁完一项、验收通过再迁下一项。

   为什么重建而不是继续改原生页：视觉一致性应该靠复用同一套组件保证，而不是在 Java 里
   逐像素复刻。笔记侧弹层、卡片、行、分段控件、滑块、开关都是现成的，键盘侧照用即可。

   迁移顺序（每项独立，做完一项验收一项）：
     1. 键盘与系统：在系统设置中启用、切换默认输入法、回切到文字键盘
     2. 悬浮面板：开关、面板两排按键（原「自定义面板按键」并入）、麦克风轻点、使用说明
     3. 按键反馈：按键震动、按键声音（它们影响所有按键，不属于悬浮面板）
     4. 键盘外观与分栏：分栏方式、间隙、高度、键间距、字号、边框、底色
     5. 自定义键盘控制键（第零排）
     6. 自定义字母键符号
     7. 拼音纠错五项开关
     8. 个人词典
     9. 离线润色：强度、三档提示词（模型入口不迁）
    10. 回切与自动恢复

   原「离线语音」项已删除：轻点手势并入「悬浮面板」（它只影响悬浮面板的麦克风），
   麦克风授权统一在设置一级的「权限」页，语音模型统一在「引擎与模型」。

   闸门⑮ 组件名单：
   components: { StatsLi } */
import { Vue } from '../vue.js'
import { StatsLi } from '../components/blocks.js'

const { computed, inject } = Vue

export const KeyboardSettingsView = {
  name: 'KeyboardSettingsView',
  components: { StatsLi },
  setup(){
    const H = inject('H');
    const items = computed(() => [
      { key: 'system', icon: 'keyboard', title: '键盘与系统', sub: '启用 · 默认键盘 · 借用键盘' },
      { key: 'panel', icon: 'grid', title: '悬浮面板', sub: '开关 · 两排按键 · 麦克风轻点' },
      { key: 'look', icon: 'monitor', title: '键盘外观与分栏', sub: '分栏 · 留白 · 高度 · 字号 · 底色' },
      { key: 'row0', icon: 'grid', title: '自定义键盘控制键', sub: '第零排 10 个槽位' },
      { key: 'feedback', icon: 'bolt', title: '按键反馈', sub: '震动 · 声音' },
      { key: 'symbols', icon: 'note', title: '自定义字母键符号', sub: '每个字母的符号集合，可增可删' },
      { key: 'repair', icon: 'refresh', title: '拼音纠错', sub: '相邻换位 · 多打删字 · 邻键替换' },
      { key: 'dictionary', icon: 'note', title: '个人词典', sub: '词条增删 · 搜索 · 清除学习记录' },
      { key: 'polish', icon: 'sparkle', title: '离线润色', sub: '强度 · 三档提示词' },
      { key: 'return', icon: 'refresh', title: '回切与自动恢复', sub: '无障碍服务状态 · 自动拉起' }
    ]);
    return { H, items };
  },
  template: `
<div class="pgroup">键盘</div>
<div class="card mine-actions">
  <stats-li v-for="it in items" :key="it.key" :icon="it.icon" :title="it.title" :sub="it.sub" @go="H.keyboardSection(it.key)"/>
</div>
<div class="pgroup">旧版入口</div>
<div class="card mine-actions">
  <stats-li icon="keyboard" title="打开旧的键盘设置页" sub="原生页，功能与上面各页一一对应" @go="H.openImePage()"/>
</div>`
};

export default KeyboardSettingsView;
