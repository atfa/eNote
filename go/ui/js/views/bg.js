/* 设置 · 后台运行（四模块重排，2026-12-12）：常驻后台、电池优化白名单与保活说明。
   从 views/settings.js 的「后台」组整体搬来，内容不变。开在第二层弹层（subSheetVue），
   分组头就是这一域的小标题。

   闸门⑮ 组件名单：本文件没有组件，模板里只有原生标签与全局的 van-switch：
   components: { } */
import { V, Vue } from '../vue.js'

const { computed, inject } = Vue

export const BgSettingsView = {
  name: 'BgSettingsView',
  components: {},
  setup(){
    const H = inject('H');
    /* 常驻后台 / 电池优化是 Android 桥的「拉」式接口：V.tick 是「原生状态可能变了」的
       纪元号，onAppResume / notifyResult 会 bump，下面显式读它才重算。 */
    const nat = () => V.tick.v;
    const keepAlive = computed(() => { nat(); return H.keepAliveOn() });
    const batteryIgn = computed(() => { nat(); return H.batteryIgnoring() });
    const keepSwCls = computed(() => { nat(); return `sw${H.keepAliveOn() ? ' on' : ''}` });
    return { H, keepAlive, batteryIgn, keepSwCls };
  },
  template: `
<div class="pgroup">后台</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)"><div><b>常驻后台</b><div style="font-size:var(--fs-xs);color:var(--dim)" v-if="keepAlive">{{ batteryIgn ? '已开启 · 已豁免电池优化' : '已开启 · 建议再豁免电池优化' }}</div><div style="font-size:var(--fs-xs);color:var(--dim)" v-else>关闭 · 只在打开 app 时可靠，后台可能收不到提醒</div></div>
  <van-switch :class="keepSwCls" :model-value="keepAlive" @update:model-value="H.toggleKeepAlive"/></div>
  <template v-if="keepAlive">
    <div class="kv" style="margin-top:var(--s2)" v-if="batteryIgn"><span>电池优化</span><span style="color:var(--ok)">已豁免，不会被冻结</span></div>
    <template v-else>
      <div style="margin-top:var(--s2);font-size:var(--fs-sm);color:var(--dim);line-height:1.8">部分系统会在后台冻结应用，连闹钟一起丢掉。标准做法是把它加进电池优化白名单：<br>① 点下面的按钮；<br>② 在列表里找到「懒得记」；<br>③ 选「不限制 / 允许后台活动」。<br>如果系统另外还有「后台高耗电」「自启动」之类的开关，一并允许。</div>
      <div class="acts"><button class="btn pri" @click="H.askBattery()">去关闭电池优化</button><button class="btn gh" @click="H.askNotify()">检查通知权限</button></div>
    </template>
  </template>
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">开启后通知栏会有一条常驻提示，这是系统允许的标准保活方式；服务每 10 分钟检查一次待办，把被系统丢掉的闹钟重新排上。仍有厂商会在后台强行冻结应用（连闹钟一起取消），app 无法绕过；那种情况下打开 app 时未完成的待办都还在「待办」页。电池优化页面的名字各厂商可能不同，这只是系统设置页，app 不侦测品牌。</div>
</div>`
};

export default BgSettingsView;