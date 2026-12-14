/* 设置 · 键盘设置（新）· 第零排。
   10 个槽位，点一格换功能，可恢复单格或全部默认。

   与旧实现（SettingsActivity.chooseKbSlots）的差别：旧页用 KeyboardRowPreview 画一排真实键，
   点键弹系统对话框；这里用网格表，每格显示键面字符 + 功能名，改过的标「已改」。 */
import { V, Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { keyboardRow0, keyboardRow0Choices, row0Picking, keyboardFlags } from '../keyboardflow.js'

const { computed, inject } = Vue

export const KeyboardRow0View = {
  name: 'KeyboardRow0View',
  components: { Ico },
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const slots = computed(() => { nat(); return keyboardRow0(); });
    const picking = computed(() => { nat(); return row0Picking.slot; });
    const choices = computed(() => { nat(); return row0Picking.slot >= 0 ? keyboardRow0Choices() : []; });
    const currentId = computed(() => {
      nat();
      const hit = keyboardRow0().find(s => s.slot === row0Picking.slot);
      return hit ? hit.id : '';
    });
    const micCount = computed(() => slots.value.filter(s => s.id === 'microphone').length);
    /* 长按空格说话：只影响底部键盘的空格键，与悬浮面板无关。 */
    const spaceHold = computed(() => { nat(); return !!keyboardFlags().spaceHoldVoice; });
    const spaceCls = computed(() => { nat(); return `sw${keyboardFlags().spaceHoldVoice ? ' on' : ''}`; });
    return { H, slots, picking, choices, currentId, micCount, spaceHold, spaceCls };
  },
  template: `
<h2>自定义键盘控制键</h2>
<div class="pgroup">第零排</div>
<div class="card">
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.7;margin-top:var(--s0)">这是底部字母键盘最上面那一排的 10 个键。点任意一格换它的功能，改过的格子标「已改」。当前有 {{ micCount }} 个麦克风键。</div>
  <div class="keygrid" style="margin-top:var(--s2)">
    <button v-for="s in slots" :key="s.slot" type="button" class="keycell" :class="{on: picking === s.slot}"
            @click="H.row0OpenPicker(s.slot)">
      <span class="kg">{{ s.glyph || '—' }}</span>
      <span class="kl">{{ s.label }}</span>
      <span v-if="s.custom" class="kd">已改</span>
    </button>
  </div>
  <div class="acts"><button class="btn gh" @click="H.row0ResetAll()">全部恢复默认</button></div>
</div>
<template v-if="picking >= 0">
  <div class="pgroup">这一格换成</div>
  <div class="card mine-actions">
    <button v-for="c in choices" :key="c.id" type="button" class="li" style="width:100%;border:0;background:transparent;text-align:start"
            @click="H.row0Choose(c.id)">
      <span class="kg" style="width:2em">{{ c.glyph || '—' }}</span>
      <span class="mine-action-copy"><b>{{ c.label }}</b></span>
      <span v-if="currentId === c.id" class="chip img">当前</span>
    </button>
    <button type="button" class="li" style="width:100%;border:0;background:transparent;text-align:start" @click="H.row0ResetPicked()">
      <span class="kg" style="width:2em">↺</span>
      <span class="mine-action-copy"><b>恢复这一格的默认</b></span>
    </button>
  </div>
</template>
<div class="pgroup">空格键</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>长按空格说话</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ spaceHold ? '开启 · 长按空格开始识别，松手写入' : '关闭 · 长按空格连续输入空格' }}</div>
    </div>
    <van-switch :class="spaceCls" :model-value="spaceHold" @update:model-value="H.setKeyboardFlag('spaceHoldVoice', $event)"/>
  </div>
  <div class="body" style="margin-top:var(--s2);line-height:1.8">轻点空格始终是空格（打拼音时提交首选候选），不受这个开关影响。开启后长按不再连续输入空格，而是开始语音识别：松手写入识别结果，滑动过取消点作废。</div>
</div>
<div class="pgroup">说明</div>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">· 带 🎙 的是麦克风，可以有一个以上，每个都能长按说话、轻点开始录音。<br>· 「思考档次」键在 关 / 轻 / 中 / 强 之间循环，键面显示当前档位。<br>· 打拼音时这一排显示候选，空格提交首选，回车输入原字母。<br>· 「切换悬浮」把输入法换成悬浮面板，同一个键在悬浮面板上叫「切换键盘」。<br>· 底部字母键盘与悬浮面板各自独立配置，改这里不影响悬浮面板。</div>
</div>`
};

export default KeyboardRow0View;
