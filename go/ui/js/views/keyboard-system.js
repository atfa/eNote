/* 设置 · 键盘设置（新）· 键盘与系统。
   对应旧原生页 SettingsHome 的「键盘与系统」卡（3 行）。迁移时改了三处功能性问题：

   1. 旧页两行「在系统设置中启用懒得敲」与「切换默认输入法」都只是跳到系统输入法页，
      用户分不清该点哪个。这里改成一张状态卡 + 三个分立的动作，每个动作对应一个明确处境：
       未启用      → 「去启用」打开系统输入法设置
       已启用未默认 → 「设为默认」
       就绪        → 「去输入框试一下」不再出现，改为「切换键盘」给需要换走的场景
   2. 「回切到文字键盘」旧实现是一个只显示名称的只读行，点开才是选择列表。现在把清单
      直接铺开成分段选择，当前项高亮，不用再点一层。
   3. 旧实现切换目标后没有提示何时生效（要等下一次键盘收起）。这里写明。

   闸门⑮ 组件名单：
   components: { Ico, StatsLi } */
import { V, Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { StatsLi } from '../components/blocks.js'
import { imeStatus, imeTargets, imeTarget, returnReady, returnStateText } from '../keyboardflow.js'

const { computed, inject } = Vue

export const KeyboardSystemView = {
  name: 'KeyboardSystemView',
  components: { Ico, StatsLi },
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const status = computed(() => { nat(); return imeStatus(); });
    const targets = computed(() => { nat(); return imeTargets(); });
    const current = computed(() => { nat(); return imeTarget(); });
    const statusTone = computed(() => {
      nat();
      const k = imeStatus().key;
      return k === 'ready' ? 'ok' : k === 'off' ? 'warn' : 'info';
    });
    const rows = computed(() => {
      nat();
      const k = imeStatus().key;
      const out = [];
      if (k === 'off') {
        out.push({ key: 'enable', icon: 'settings', title: '去启用懒得记键盘',
                   sub: '打开系统输入法设置，在列表里勾选「懒得记」' });
      } else if (k === 'on-not-default') {
        out.push({ key: 'default', icon: 'check-circle', title: '设为默认键盘',
                   sub: '让别的 app 里默认弹出懒得记键盘' });
      }
      out.push({ key: 'settings', icon: 'settings', title: '系统输入法设置',
                 sub: '启用 / 停用键盘、调整系统级输入法选项' });
      return out;
    });
    const retReady = computed(() => { nat(); return returnReady(); });
    const retText = computed(() => { nat(); return returnStateText(); });
    const retSwCls = computed(() => { nat(); return `sw${returnReady() ? ' on' : ''}`; });
    return { H, status, statusTone, rows, targets, current, retReady, retText, retSwCls };
  },
  template: `
<h2>键盘与系统</h2>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>{{ status.title }}</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ status.detail }}</div>
    </div>
    <span class="chip" :class="statusTone === 'ok' ? 'img' : (statusTone === 'warn' ? 'pend' : '')">{{ status.key === 'ready' ? '就绪' : (status.key === 'off' ? '未启用' : '待设默认') }}</span>
  </div>
</div>
<div class="pgroup">动作</div>
<div class="card mine-actions">
  <stats-li v-for="r in rows" :key="r.key" :icon="r.icon" :title="r.title" :sub="r.sub" @go="H.imeAction(r.key)"/>
</div>
<div class="pgroup">借用键盘</div>
<div class="card">
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.7;margin-top:var(--s0)">临时想输入些东西、又找不到懒得记的输入选项时，可以从键盘横滑借用一个你更习惯的键盘；它收起后自动切回懒得记。下面选的就是借用哪个。</div>
  <div v-if="!targets.length" class="body" style="margin-top:var(--s2)">系统里没有其它已启用的文字键盘。先在「系统输入法设置」里启用一个。</div>
  <div v-else style="margin-top:var(--s2)">
    <button v-for="t in targets" :key="t.id" type="button" class="li" style="width:100%;border:0;background:transparent;text-align:start"
            @click="H.imePickTarget(t.id)">
      <span class="mine-action-copy">
        <b>{{ t.label }}</b>
        <span>{{ t.pkg }}</span>
      </span>
      <span v-if="current === t.id" class="chip img">当前</span>
    </button>
  </div>
  <div class="acts" v-if="current"><button class="btn gh" @click="H.imePickTarget(current)">清空借用目标</button></div>
</div>
<div class="pgroup">回切服务</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>保持回切可用</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ retText }}</div>
    </div>
    <van-switch :class="retSwCls" :model-value="retReady" @update:model-value="H.toggleReturn"/>
  </div>
  <div class="acts"><button class="btn gh" @click="H.openA11ySettings">打开系统无障碍设置</button></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2);line-height:1.7">回切靠系统的无障碍服务实现。它不可用时点上面的开关会立即重新拉起（不等退避）；系统可能在后台回收它，那是这里开关要保证的。要彻底关闭，请到系统无障碍设置里关掉「懒得记 回切服务」。</div>
</div>`
};

export default KeyboardSystemView;
