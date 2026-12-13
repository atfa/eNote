/* 设置 · 键盘设置（新）· 自定义字母键符号。
   26 个字母各两个符号，长按字母键出符号。点一个字母，从候选表里挑第一个符号。

   与旧实现（SettingsActivity.chooseKeySymbols）的差别：旧页每次改完符号都重建整个
   26 行页面（chooseKeySymbols() 递归调自己），滚动位置丢失。这里只改一行。 */
import { V, Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { keySymbols, symbolChoices, symbolPicking, currentSymbols } from '../keyboardflow.js'

const { computed, inject } = Vue

export const KeyboardSymbolsView = {
  name: 'KeyboardSymbolsView',
  components: { Ico },
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const letters = computed(() => { nat(); return keySymbols(); });
    const picking = computed(() => { nat(); return symbolPicking.letter; });
    const choices = computed(() => {
      nat();
      return symbolPicking.letter ? symbolChoices(symbolPicking.letter) : [];
    });
    /* 当前生效的符号：自定义优先，否则内置。与键盘绘制取值顺序一致。 */
    const current = computed(() => {
      nat();
      return symbolPicking.letter ? currentSymbols(symbolPicking.letter) : [];
    });
    const isCustom = computed(() => {
      nat();
      const hit = keySymbols().find(k => k.letter === symbolPicking.letter);
      return !!(hit && hit.custom);
    });
    return { H, letters, picking, choices, current, isCustom };
  },
  template: `
<h2>自定义字母键符号</h2>
<div class="pgroup">字母</div>
<div class="card">
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.7;margin-top:var(--s0)">长按字母键会输入它的符号。每个字母配两个：第一个是长按默认出的，第二个备用。点一个字母改它的符号。</div>
  <div class="symgrid" style="margin-top:var(--s2)">
    <button v-for="k in letters" :key="k.letter" type="button" class="symcell" :class="{on: picking === k.letter}"
            @click="H.symbolOpenPicker(k.letter)">
      <b>{{ k.letter }}</b>
      <span>{{ (k.symbols || []).join(' ') || '—' }}</span>
    </button>
  </div>
</div>
<template v-if="picking">
  <div class="pgroup">{{ picking }} 的符号</div>
  <div class="card">
    <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s0);line-height:1.6">现在生效的符号（按顺序取前两个画在键角）。点 × 删掉一个，删空就是长按不出候选。</div>
    <div class="sympick" style="margin-top:var(--s2)">
      <button v-for="s in current" :key="'c-' + s" type="button" class="symbtn on" @click="H.symbolRemove(s)">
        {{ s }} <span style="opacity:.6">×</span>
      </button>
      <span v-if="!current.length" style="font-size:var(--fs-xs);color:var(--dim)">这个字母当前没有符号</span>
    </div>
    <div v-if="isCustom" style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">已改为自定义。点下面的符号可以继续加。</div>
    <div v-else style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">当前是内置默认。点下面的符号会开始自定义。</div>
    <div class="sympick" style="margin-top:var(--s2)">
      <button v-for="s in choices" :key="'o-' + s" type="button" class="symbtn"
              :class="{dim: current.indexOf(s) >= 0}"
              @click="H.symbolChoose(s)">{{ s }}</button>
    </div>
    <div class="acts"><button class="btn gh" @click="H.symbolResetPicked()">恢复这个字母的默认</button></div>
  </div>
</template>`
};

export default KeyboardSymbolsView;
