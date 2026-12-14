/* 设置 · 键盘设置（新）· 悬浮面板。
   对应旧原生页的「输入面板」卡里与悬浮窗相关的部分：悬浮面板开关 + 自定义面板按键。

   与旧实现的三处差别（旧实现见 SettingsActivity.chooseQuickSlot）：
   1. 旧的是「先画一张面板示意图，点键弹系统对话框」。示意图不可滚动、不可改，选择器是
      原生 AlertDialog。这里改成两行槽位表：每格显示当前键面字符，点开换成动作清单，
      改过的格子标「已改」——旧实现看不出哪些键动过。
   2. 旧的选择器只有动作列表，没有「当前是哪个」。这里当前项高亮。
   3. 旧实现只有单键恢复默认（长按），没有全部恢复。这里两个都有。

   闸门⑮ 组件名单：
   components: { Ico } */
import { V, Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
/* 只读函数从这里取；写操作一律走宿主 H（模板里的 @click 必须能在导出表里解析到，
   闸门①b 认的是 window 上的名字，直接 import 进来的函数在模板里点得到但闸门看不到）。 */
import { floatingPanel, quickSlots, quickChoices, quickPicking, returnReady, keyboardFlags } from '../keyboardflow.js'

const { computed, inject } = Vue

export const KeyboardPanelView = {
  name: 'KeyboardPanelView',
  components: { Ico },
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const floating = computed(() => { nat(); return floatingPanel(); });
    const swCls = computed(() => { nat(); return `sw${floatingPanel() ? ' on' : ''}`; });
    const slots = computed(() => { nat(); return quickSlots(); });
    const topRow = computed(() => slots.value.filter(s => s.row === 0));
    const bottomRow = computed(() => slots.value.filter(s => s.row === 1));
    /* 选中哪个槽位由 flow 持有（quickPicking），模板里点的是宿主函数 H.quickOpenPicker 等。 */
    const picking = computed(() => { nat(); return quickPicking.slot; });
    const choices = computed(() => { nat(); return quickPicking.slot >= 0 ? quickChoices() : []; });
    const currentId = computed(() => {
      nat();
      const hit = quickSlots().find(s => s.slot === quickPicking.slot);
      return hit ? hit.id : '';
    });
    /* 悬浮面板的窗口由回切服务（无障碍）持有：无障碍没开时，开了这个开关也不会出现圆点。
       旧实现没有这层提示，用户只会觉得「开关没用」。 */
    const retReady = computed(() => { nat(); return returnReady(); });
    /* 轻点手势：tapToTalk 只影响悬浮面板的麦克风（VoiceGestureButton 只在 FloatingControl 里创建），
       底部字母键盘的麦克风由 LetterKeyboard 处理、不经过它。所以这一项归在这里，不在键盘层。 */
    const tap = computed(() => { nat(); return !!keyboardFlags().tapToTalk; });
    const tapCls = computed(() => { nat(); return `sw${keyboardFlags().tapToTalk ? ' on' : ''}`; });
    return { H, floating, swCls, slots, topRow, bottomRow, picking, choices, currentId, retReady, tap, tapCls };
  },
  template: `
<h2>悬浮面板</h2>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>使用悬浮面板</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ floating ? '开启 · 键盘以悬浮窗显示，可上下拖动' : '关闭 · 键盘贴在屏幕底部' }}</div>
    </div>
    <van-switch :class="swCls" :model-value="floating" @update:model-value="H.setFloatingPanel"/>
  </div>
  <div v-if="!retReady" class="errbox" style="margin-top:var(--s2)">悬浮面板由「回切服务」的无障碍能力承载。它当前不可用，所以打开这个开关也不会出现悬浮圆点——请先到「键盘与系统 → 回切服务」把无障碍服务拉起来。</div>
  <div v-else-if="floating" style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2);line-height:1.6">已开启。切到任意输入框，悬浮圆点会出现在屏幕上；点它展开面板。</div>
</div>
<div class="pgroup">面板按键</div>
<div class="card">
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.7;margin-top:var(--s0)">点任意一格换它的功能。上排 6 个、下排 6 个，中间 2×2 是麦克风，不在这里改。改过的格子标「已改」。</div>
  <div class="keygrid" style="margin-top:var(--s2)">
    <button v-for="s in topRow" :key="s.slot" type="button" class="keycell" :class="{on: picking === s.slot}"
            @click="H.quickOpenPicker(s.slot)">
      <span class="kg">{{ s.glyph || '—' }}</span>
      <span class="kl">{{ s.label }}</span>
      <span v-if="s.custom" class="kd">已改</span>
    </button>
  </div>
  <div class="keygrid" style="margin-top:var(--s2)">
    <button v-for="s in bottomRow" :key="s.slot" type="button" class="keycell" :class="{on: picking === s.slot}"
            @click="H.quickOpenPicker(s.slot)">
      <span class="kg">{{ s.glyph || '—' }}</span>
      <span class="kl">{{ s.label }}</span>
      <span v-if="s.custom" class="kd">已改</span>
    </button>
  </div>
  <div class="acts"><button class="btn gh" @click="H.resetAllQuickSlots()">全部恢复默认</button></div>
</div>
<template v-if="picking >= 0">
  <div class="pgroup">这一格换成</div>
  <div class="card mine-actions">
    <button v-for="c in choices" :key="c.id" type="button" class="li" style="width:100%;border:0;background:transparent;text-align:start"
            @click="H.quickChoose(c.id)">
      <span class="kg" style="width:2em">{{ c.glyph || '—' }}</span>
      <span class="mine-action-copy"><b>{{ c.label }}</b></span>
      <span v-if="currentId === c.id" class="chip img">当前</span>
    </button>
    <button type="button" class="li" style="width:100%;border:0;background:transparent;text-align:start" @click="H.quickResetPicked()">
      <span class="kg" style="width:2em">↺</span>
      <span class="mine-action-copy"><b>恢复这一格的默认</b></span>
    </button>
  </div>
</template>
<div class="pgroup">麦克风轻点</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>轻点麦克风录音</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ tap ? '轻点开始录音，再点一次写入识别文字' : '关闭时轻点麦克风输入一个空格' }}</div>
    </div>
    <van-switch :class="tapCls" :model-value="tap" @update:model-value="H.setKeyboardFlag('tapToTalk', $event)"/>
  </div>
  <div class="body" style="margin-top:var(--s2);line-height:1.8">只管悬浮面板中间那个麦克风。底部字母键盘的麦克风不受这个开关影响。长按说话、松手写入始终可用；开启轻点后，第二次按下再上滑过取消点仍然整段作废。</div>
</div>
<div class="pgroup">使用说明</div>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">· 展开后按住顶部横条上下拖，收起时直接拖圆点；松手记住高度。<br>· 水平位置固定，不会被拖走。<br>· 长按麦克风说话（松手写入、上滑取消），轻点麦克风默认输入空格。<br>· 「强度切换」键在 不润色 / 纠错 / 整理 / 重写 之间循环，键面显示当前档位。<br>· 「三方键盘」借用你配置的文字键盘，回来后自动切回。<br>· 「切换键盘」把输入法换回贴底的字母键盘，同一个键在那边叫「切换悬浮」。</div>
</div>`
};

export default KeyboardPanelView;
