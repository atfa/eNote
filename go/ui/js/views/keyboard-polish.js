/* 设置 · 键盘设置（新）· 离线润色。
   迁「润色强度」与「三档提示词」；润色模型的导入不迁——那份权重与笔记侧共用，
   统一在「引擎与模型 → 本机模型」，旧实现两处都能导入是重复入口。

   强度用分段控件而不是点击循环（旧实现是点一行循环 不润色→纠错→整理→重写）：
   四档一次看清、能直接点到想要的档，不用循环找。 */
import { V, Vue } from '../vue.js'
import { keyboardFlags, polishPrompt, promptEditing } from '../keyboardflow.js'

const { computed, inject } = Vue

const LEVELS = [
  { level: 0, name: '不润色', sub: '原文直接写入，不加载模型' },
  { level: 1, name: '纠错', sub: '只删口头语与重复，补标点、修错字' },
  { level: 2, name: '整理', sub: '可合并拆分句子、调语序，不引入新事实' },
  { level: 3, name: '重写', sub: '全文梳理成书面稿，仅多行输入' }
]

export const KeyboardPolishView = {
  name: 'KeyboardPolishView',
  components: {},
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const flags = computed(() => { nat(); return keyboardFlags(); });
    const level = computed(() => Number(flags.value.polishLevel) || 0);
    const levelName = computed(() => (LEVELS[level.value] || LEVELS[0]).name);
    /* 三档提示词的摘要：改过 / 内置。 */
    const prompts = computed(() => {
      nat();
      return LEVELS.filter(l => l.level > 0).map(l => {
        const info = polishPrompt(l.level);
        return {
          level: l.level, name: l.name,
          edited: !!info.edited,
          summary: info.edited ? '已改写' : '内置'
        };
      });
    });
    const editing = computed(() => { nat(); return promptEditing.level; });
    /* 草稿来自 flow 的模块级状态：textarea 受控，草稿必须活过重渲染。 */
    const editingText = computed(() => { nat(); return promptEditing.draft; });
    const editingName = computed(() => {
      const l = LEVELS.find(x => x.level === promptEditing.level);
      return l ? l.name : '';
    });
    return { H, LEVELS, level, levelName, prompts, editing, editingText, editingName };
  },
  template: `
<h2>离线润色</h2>
<div class="pgroup">强度</div>
<div class="card">
  <div class="seg" style="margin-top:var(--s0)">
    <button v-for="l in LEVELS" :key="l.level" :class="level === l.level ? 'on' : ''"
            @click="H.setKeyboardFlag('polishLevel', l.level)">{{ l.name }}</button>
  </div>
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2);line-height:1.7">{{ levelName }}：{{ LEVELS[level].sub }}。档位是全局设置，悬浮面板的「强度切换」键与这里同步。</div>
</div>
<div class="pgroup">三档提示词</div>
<div class="card mine-actions">
  <button v-for="p in prompts" :key="p.level" type="button" class="li"
          style="width:100%;border:0;background:transparent;text-align:start"
          @click="H.promptOpen(p.level)">
    <span class="mine-action-copy"><b>{{ p.name }}</b><span>{{ p.summary }}</span></span>
    <span class="chip" :class="p.edited ? 'ai' : ''">{{ p.edited ? '已改写' : '内置' }}</span>
  </button>
</div>
<template v-if="editing">
  <div class="pgroup">{{ editingName }} · 系统提示词</div>
  <div class="card">
    <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.7;margin-top:var(--s0)">这段文字每次都会参与 prefill，越短越快。留空并保存等于恢复内置措辞。</div>
    <textarea id="kpRules" rows="10" style="width:100%;margin-top:var(--s2);font-size:var(--fs-sm);line-height:1.6"
              :value.attr="editingText" @input="H.promptDraft($event.target.value)"></textarea>
    <div class="acts">
      <button class="btn pri" @click="H.promptSave(editing)">保存</button>
      <button class="btn gh" @click="H.promptReset(editing)">恢复内置</button>
      <button class="btn gh" @click="H.promptOpen(editing)">取消</button>
    </div>
  </div>
</template>
<div class="pgroup">模型</div>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">润色模型与笔记解析共用同一份权重，统一在「设置 → 引擎与模型 → 本机模型」导入。这里不再重复给入口。</div>
</div>`
};

export default KeyboardPolishView;
