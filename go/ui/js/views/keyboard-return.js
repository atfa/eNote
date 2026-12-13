/* 设置 · 键盘设置（新）· 回切与自动恢复。
   回切服务是可选的无障碍能力：从键盘横滑借用文字键盘，那个键盘消失后把键盘切回来。

   与旧实现（ReturnPage）的差别：旧页只有「自动回切」一行状态 + 两个动作入口，
   状态文字是整句话，用户看不出「该做什么」。这里把状态机拆成「当前状态 + 下一步该做什么」
   两行，并把「重新拉起」做成显式按钮——无障碍服务被系统回收时，本地能救，不必等退避。 */
import { V, Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { returnReady, keeperStatus } from '../keyboardflow.js'

const { computed, inject } = Vue

export const KeyboardReturnView = {
  name: 'KeyboardReturnView',
  components: { Ico },
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const ready = computed(() => { nat(); return returnReady(); });
    const stateText = computed(() => { nat(); return H.returnStateText ? H.returnStateText() : ''; });
    const keeper = computed(() => { nat(); return keeperStatus(); });
    const keeperOn = computed(() => keeper.value === '已开启');
    return { H, ready, stateText, keeper, keeperOn };
  },
  template: `
<h2>回切与自动恢复</h2>
<div class="pgroup">回切服务</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>自动回切</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ stateText }}</div>
    </div>
    <span class="chip" :class="ready ? 'img' : 'pend'">{{ ready ? '可用' : '不可用' }}</span>
  </div>
  <div class="body" style="margin-top:var(--s2);line-height:1.8">从键盘横滑借用文字键盘后，那个键盘一消失，回切服务就把懒得记切回来。它只通过窗口类型和状态判断键盘是否收起，不读取输入框内容，不模拟点击，不联网。</div>
  <div class="acts">
    <button class="btn pri" v-if="!ready" @click="H.permA11y()">去授权</button>
    <button class="btn gh" v-else @click="H.permA11y()">重新拉起服务</button>
  </div>
  <div v-if="!ready" class="errbox" style="margin-top:var(--s2)">不可用时点上面这个按钮：先尝试本地重新拉起（不用等系统退避），再打开系统无障碍页由你勾选。系统回收服务时本地能救；你手动关掉时只能去系统页重新勾选。</div>
</div>
<div class="pgroup">自动恢复</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>自动恢复无障碍</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ keeper }}</div>
    </div>
    <span class="chip" :class="keeperOn ? 'img' : 'pend'">{{ keeperOn ? '运行中' : '未开启' }}</span>
  </div>
  <div class="body" style="margin-top:var(--s2);line-height:1.8">开启后，被系统关掉或连接异常的回切服务会被自动重新拉起。它需要系统设置权限（通过 Shizuku 授权）。</div>
  <div class="acts"><button class="btn" @click="H.manageRecovery()">{{ keeperOn ? '管理' : '开启自动恢复' }}</button></div>
  <div class="errbox" style="margin-top:var(--s2)">系统无法区分「你手动关掉无障碍」和「系统自动关掉」。想彻底关闭回切时，请先在这里关掉自动恢复，否则它会被重新打开。</div>
</div>
<div class="pgroup">边界</div>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">· 需要 Android 11 及以上。<br>· 窗口信号不足时请手动切回，回切服务不会强行干预。<br>· 不开启也能用：手动在系统输入法切换器里切回即可，只是每次借用文字键盘后都要手动一次。</div>
</div>`
};

export default KeyboardReturnView;
