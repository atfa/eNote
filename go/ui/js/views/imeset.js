/* 设置 → 输入法（二级弹层）：原 lazytype 独立 app 并进来之后的总开关与首次引导。
   开关的状态源是 Android 桥的现读接口（系统 enabled_input_methods / default_input_method），
   不在 settings.json 里另存一份——存了就会和系统漂。时序与常驻后台开关（remindflow.js）
   一致：拉式接口不可观察，applyIme 后 settingsRefresh() 重读，computed 显式绑 V.tick 纪元号
   （见 views/settings.js 的 nat 注释）。

   三态引导（「启用输入法 + 设为默认」拆成用户看得见的两步）：
     未开启   → 说明 + 「开启」按钮（开启时 Java 侧同时进启用列表并设为默认）
     已开启·默认 → 成功态，开关留在页上可随时关
     已开启·非默认 → 「设为默认键盘」按钮（vivo 上写了 secure settings 后当前焦点
                     窗口往往不立刻换键盘，这一下是给用户的那个显式动作）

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
      /* 系统已启用自家键盘？没启用时整页只留引导 + 开启按钮。 */
      on: computed(() => { nat(); return H.imeOn() }),
      /* 当前默认键盘是不是自家：决定是成功态还是「设为默认」引导态。 */
      sel: computed(() => { nat(); return H.imeSelected() }),
      swCls: computed(() => { nat(); return `sw${H.imeOn() ? ' on' : ''}` })
    }
  },
  template: `
<h2>输入法</h2>
<div class="card" v-if="!on">
  <div class="row between" style="margin-top:var(--s0)"><div><b>懒得记键盘</b><div style="font-size:var(--fs-xs);color:var(--dim)">未开启 · 系统输入法列表里没有它</div></div>
  <button class="btn pri" @click="H.toggleIme()">开启</button></div>
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">开启后它会进系统输入法列表并设为默认；要打中文时键盘就是「懒得记键盘」。键位、个人词典与离线润色在键盘自己的设置页里调。</div>
</div>
<div class="card" v-else>
  <div class="row between" style="margin-top:var(--s0)"><div><b>懒得记键盘</b><div style="font-size:var(--fs-xs);color:var(--dim)">{{ sel ? '已开启 · 当前默认键盘' : '已开启 · 还不是默认键盘' }}</div></div>
  <van-switch :class="swCls" :model-value="on" @update:model-value="H.toggleIme"/></div>
  <template v-if="!sel">
    <div class="acts"><button class="btn pri" @click="H.imeSetDefault()">设为默认键盘</button></div>
    <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">点了还没变的话，在任意输入框唤起键盘后长按「切换输入法」图标选它，或打开下面的键盘设置。</div>
  </template>
  <template v-else>
    <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">键盘与笔记同一个 app：拼音键盘、内嵌的离线语音（按住说话 / 点按免手持）、键盘收起后自动切回。悬浮面板、个人词典与离线润色在键盘自己的设置页里。</div>
    <div class="acts"><button class="btn" @click="H.openImePage()">打开键盘设置</button></div>
  </template>
</div>
`
};
