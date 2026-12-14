/* 设置 · 键盘设置 · 键盘外观与分栏。
   10 个参数一次读全（keyboardLook），写入走白名单 setKeyboardLook；每次写入都会让正在跑的
   键盘重建（字号与间距是视图的 final 字段，只 reload 槽位不够）。

   与旧原生页的差别：底部那块「实时预览」由 CSS 画近似示意，不再用 KeyboardPreview 按真实
   布局绘制。示意只回答一个问题——这一档看起来是什么样——所以键数与真实键盘一致（10/9/7），
   尺寸按参数缩放；数值以自定义属性传给 CSS，单位在样式表里补（闸门③ 只认刻度 token）。

   滑块的两个事件分工：@update:model-value 只更新草稿（示意与数字跟着动），@change 才写回
   Java。每次 input 都写会触发 rebuildKeyboard，滑一次重建几十次。

   闸门⑮ 组件名单：
   components: {} */
import { V, Vue } from '../vue.js'
import { keyboardPalette, lookMerged } from '../keyboardflow.js'

const { computed, inject } = Vue

const SPLIT_LABELS = ['自动', '单栏', '双栏']
const ROWS = [10, 9, 7]

export const KeyboardLookView = {
  name: 'KeyboardLookView',
  components: {},
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const look = computed(() => { nat(); return lookMerged(); });
    const palette = computed(() => { nat(); return keyboardPalette(); });
    /* 双栏在窄屏（<600dp）会把每个键压到点不准，与底部键盘的判定同一条线。 */
    const wide = computed(() => (window.innerWidth || 0) >= 600);
    const splitMode = computed(() => {
      const stored = look.value.splitMode || 0;
      return !wide.value && stored === 2 ? 0 : stored;
    });
    const splitClasses = computed(() => SPLIT_LABELS.map((_, i) => {
      if (i === 2 && !wide.value) return 'segcell off';
      return splitMode.value === i ? 'segcell on' : 'segcell';
    }));
    const colourName = computed(() => {
      const hit = palette.value.find(p => p.value === look.value.keyColor);
      return hit ? hit.label : '灰白';
    });
    const colourOf = value => {
      const v = Number(value) || 0x24FFFFFF;
      const a = ((v >>> 24) & 255) / 255;
      return 'rgba(' + ((v >>> 16) & 255) + ',' + ((v >>> 8) & 255) + ',' + (v & 255) + ',' + a.toFixed(3) + ')';
    };
    /* 示意用的四个自定义属性：键高、键间距、底色、分栏空隙。单位在 CSS 里补。 */
    const previewVars = computed(() => {
      const l = look.value;
      return '--kh:' + Math.round((l.keyHeight || 46) * .62)
        + ';--kg:' + Math.round((l.keyGap || 0) * .5)
        + ';--kc:' + colourOf(l.keyColor)
        + ';--ksplit:' + Math.round((l.splitPercent || 20) * .5);
    });
    return { H, look, palette, wide, splitMode, splitClasses, colourName, colourOf,
             previewVars, rows: ROWS, SPLIT_LABELS };
  },
  template: `
<h2>键盘外观与分栏</h2>
<div class="pgroup">分栏</div>
<div class="card">
  <div class="row between">
    <div style="flex:1;min-width:0">
      <b>分栏方式</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ wide ? '宽屏时左右分开' : '窄屏只按单栏生效，横屏或展开后才会分开' }}</div>
    </div>
  </div>
  <div class="seg" style="margin-top:var(--s2)">
    <button v-for="(name, i) in SPLIT_LABELS" :key="name" :class="splitClasses[i]"
            :disabled="i === 2 && !wide" @click="H.setKeyboardLook('splitMode', i)">{{ name }}</button>
  </div>
</div>
<div class="pgroup">尺寸</div>
<div class="card">
  <div class="row between"><b>左右留白</b><span style="color:var(--jade-bright)">{{ look.sideMargin }}%</span></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.6">键盘离屏幕左右边缘的距离，屏幕宽度的百分比；仅横屏或展开后的宽屏生效。</div>
  <van-slider style="margin-top:var(--s2)" :min="0" :max="20" :step="1" :model-value="look.sideMargin"
              @update:model-value="H.lookPreview('sideMargin', $event)" @change="H.setKeyboardLook('sideMargin', $event)"/>
  <div class="row between" style="margin-top:var(--s2)"><b>分栏间隙</b><span style="color:var(--jade-bright)">{{ look.splitPercent }}%</span></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.6">分栏时两半之间空出的宽度，屏幕宽度的百分比。</div>
  <van-slider style="margin-top:var(--s2)" :min="10" :max="50" :step="1" :model-value="look.splitPercent"
              @update:model-value="H.lookPreview('splitPercent', $event)" @change="H.setKeyboardLook('splitPercent', $event)"/>
  <div class="row between" style="margin-top:var(--s2)"><b>键盘高度</b><span style="color:var(--jade-bright)">{{ look.keyHeight }}dp</span></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.6">每一排按键的高度。</div>
  <van-slider style="margin-top:var(--s2)" :min="34" :max="64" :step="1" :model-value="look.keyHeight"
              @update:model-value="H.lookPreview('keyHeight', $event)" @change="H.setKeyboardLook('keyHeight', $event)"/>
  <div class="row between" style="margin-top:var(--s2)"><b>键间距</b><span style="color:var(--jade-bright)">{{ look.keyGap }}dp</span></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.6">按键之间的留白，点按仍覆盖缝隙。</div>
  <van-slider style="margin-top:var(--s2)" :min="0" :max="10" :step="1" :model-value="look.keyGap"
              @update:model-value="H.lookPreview('keyGap', $event)" @change="H.setKeyboardLook('keyGap', $event)"/>
</div>
<div class="pgroup">字号</div>
<div class="card">
  <div class="row between"><b>键盘字号</b><span style="color:var(--jade-bright)">{{ look.fontSize }}sp</span></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.6">字母与数字键的标签大小。</div>
  <van-slider style="margin-top:var(--s2)" :min="14" :max="28" :step="1" :model-value="look.fontSize"
              @update:model-value="H.lookPreview('fontSize', $event)" @change="H.setKeyboardLook('fontSize', $event)"/>
  <div class="row between" style="margin-top:var(--s2)"><b>候选词字号</b><span style="color:var(--jade-bright)">{{ look.candidateFontSize }}sp</span></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.6">候选栏文字大小。</div>
  <van-slider style="margin-top:var(--s2)" :min="12" :max="22" :step="1" :model-value="look.candidateFontSize"
              @update:model-value="H.lookPreview('candidateFontSize', $event)" @change="H.setKeyboardLook('candidateFontSize', $event)"/>
  <div class="row between" style="margin-top:var(--s2)"><b>语音预览字号</b><span style="color:var(--jade-bright)">{{ look.voiceFontSize }}sp</span></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.6">识别文字大小。</div>
  <van-slider style="margin-top:var(--s2)" :min="12" :max="22" :step="1" :model-value="look.voiceFontSize"
              @update:model-value="H.lookPreview('voiceFontSize', $event)" @change="H.setKeyboardLook('voiceFontSize', $event)"/>
</div>
<div class="pgroup">底色与边框</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>按键边框</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ look.keyBorder ? '开启 · 按键带一圈细边' : '关闭 · 只保留底色' }}</div>
    </div>
    <van-switch :model-value="!!look.keyBorder" @update:model-value="H.setKeyboardLook('keyBorder', $event ? 1 : 0)"/>
  </div>
  <div class="row between" style="margin-top:var(--s2)"><b>按键底色</b><span style="color:var(--dim)">{{ colourName }}</span></div>
  <div class="swatchrow">
    <button v-for="p in palette" :key="p.value" type="button" class="swatch"
            :style="{background: colourOf(p.value)}" @click="H.setKeyboardLook('keyColor', p.value)">{{ p.label }}</button>
  </div>
</div>
<div class="pgroup">实时预览</div>
<div class="card">
  <div class="kprev" :style="previewVars">
    <div v-for="(count, i) in rows" :key="i" class="kprev-row">
      <div class="kprev-half">
        <div v-for="n in count" :key="n" class="kprev-key" :class="{edge: look.keyBorder}"></div>
      </div>
      <div v-if="splitMode === 2" class="kprev-gap"></div>
    </div>
  </div>
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2);line-height:1.6">示意按当前参数缩放，实际键盘在输入框里即时生效。</div>
</div>`
};

export default KeyboardLookView;
