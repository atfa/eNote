/* 设置 → 输入法（二级弹层）：原 lazytype 独立 app 并进来之后的总开关。
   开关的状态源是 Android 桥的现读接口（系统 enabled_input_methods / default_input_method），
   不在 settings.json 里另存一份——存了就会和系统漂。时序与常驻后台开关（remindflow.js）
   一致：拉式接口不可观察，applyIme 后 settingsRefresh() 重读，computed 显式绑 V.tick 纪元号
   （见 views/settings.js 的 nat 注释）。

   闸门⑮：模板里的 H.xxx 必须进 app.js 的 HOST_KEYS['sheet:ime']，漏了是「点了没反应」。 */
import { Vue } from '../vue.js'
import { V } from '../vue.js'

const { computed, inject } = Vue

export const ImeSheetView = {
  name: 'ImeSheetView',
  setup(){
    const H = inject('H');
    const nat = () => V.tick.v;
    return {
      H,
      /* 系统已启用自家键盘？关闭时整页只留这一行 + 重新开启按钮（列表里没了就没别的可说）。 */
      on: computed(() => { nat(); return H.imeOn() }),
      /* 当前默认键盘是不是自家：决定副标题是「默认」还是「已启用，去切换器里选它」。 */
      sel: computed(() => { nat(); return H.imeSelected() }),
      swCls: computed(() => { nat(); return `sw${H.imeOn() ? ' on' : ''}` })
    }
  },
  template: `
<h2>输入法</h2>
<div class="card" v-if="on">
  <div class="row between" style="margin-top:var(--s0)"><div><b>懒得记键盘</b><div style="font-size:var(--fs-xs);color:var(--dim)">{{ sel ? '已开启 · 当前默认键盘' : '已开启 · 在系统输入法选择器里可切换到它' }}</div></div>
  <van-switch :class="swCls" :model-value="on" @update:model-value="H.toggleIme"/></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">键盘与笔记同一个 app：拼音键盘、内嵌的离线语音（按住说话 / 点按免手持）、键盘收起后自动切回，都在系统输入法设置里可单独调整。</div>
  <div class="acts"><button class="btn" @click="H.openImePage()">打开键盘设置</button></div>
</div>
<div class="card" v-else>
  <div class="row between" style="margin-top:var(--s0)"><div><b>懒得记键盘</b><div style="font-size:var(--fs-xs);color:var(--dim)">已关闭 · 系统输入法列表里没有它</div></div>
  <button class="btn pri" @click="H.toggleIme()">开启</button></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">开启后它会出现在系统输入法选择器里；打中文时切到「懒得记键盘」即可。</div>
</div>
`
};
