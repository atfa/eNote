/* 设置 · 键盘设置（新）· 按键反馈。
   旧实现把「按键震动」「按键声音」放在「输入面板」卡里，语义不对：它们影响所有按键，
   不只悬浮面板。这一项单独成页。 */
import { V, Vue } from '../vue.js'
import { keyboardFlags } from '../keyboardflow.js'

const { computed, inject } = Vue

export const KeyboardFeedbackView = {
  name: 'KeyboardFeedbackView',
  components: {},
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const flags = computed(() => { nat(); return keyboardFlags(); });
    const vib = computed(() => !!flags.value.vibration);
    const snd = computed(() => !!flags.value.sound);
    const vibCls = computed(() => { nat(); return `sw${flags.value.vibration ? ' on' : ''}`; });
    const sndCls = computed(() => { nat(); return `sw${flags.value.sound ? ' on' : ''}`; });
    return { H, vib, snd, vibCls, sndCls };
  },
  template: `
<h2>按键反馈</h2>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>按键震动</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1)">每按一个键短振动一次</div>
    </div>
    <van-switch :class="vibCls" :model-value="vib" @update:model-value="H.setKeyboardFlag('vibration', $event)"/>
  </div>
  <div class="row between" style="margin-top:var(--s2)">
    <div style="flex:1;min-width:0">
      <b>按键声音</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1)">按键点击音，音量跟随系统</div>
    </div>
    <van-switch :class="sndCls" :model-value="snd" @update:model-value="H.setKeyboardFlag('sound', $event)"/>
  </div>
</div>
<div class="pgroup">说明</div>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">这两项作用于所有按键（字母、控制键、悬浮面板）。震动走系统的轻触反馈，系统里把「触摸振动」整体关掉时这里也无效。</div>
</div>`
};

export default KeyboardFeedbackView;
