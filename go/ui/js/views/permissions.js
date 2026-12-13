/* 设置 · 权限（一级入口，2026-12-13）。
   把所有授权集中到一页：用户不用在「记事本」「键盘与系统」里各处找入口。
   一页三组，不设二级页面——每组是一张卡，组标题就是视觉分隔。

   每行统一为：标题 + 当前状态（一句话）+ 右侧动作（去授权 / 已授予）。
   状态全部来自 Bridge.permissionsState() 的一次读取，不在前端缓存。

   与旧位置的差别：这些授权原来散在「记事本·提醒」「记事本·后台」「键盘与系统」里，
   同一项在两处出现。现在只在权限页给入口，原处只保留功能开关本身。

   闸门⑮ 组件名单：
   components: { Ico } */
import { V, Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { permissionsState } from '../permissionsflow.js'

const { computed, inject } = Vue

export const PermissionsView = {
  name: 'PermissionsView',
  components: { Ico },
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const state = computed(() => { nat(); return permissionsState(); });
    const ok = key => !!(state.value[key] && state.value[key].granted);

    /* 三组，每组若干行。action 是宿主上的函数名（闸门①b 要求模板里的调用能在导出表解析）。 */
    const groups = computed(() => {
      nat();
      return [
        {
          title: '输入法',
          rows: [
            { key: 'imeOn', title: '启用懒得记键盘', sub: '系统输入法列表里要有它，否则打不出中文',
              granted: ok('imeOn'), onText: '去启用' },
            { key: 'imeDefault', title: '设为默认键盘', sub: '让别的 app 里默认弹出懒得记键盘',
              granted: ok('imeDefault'), onText: '设为默认' },
            { key: 'a11y', title: '回切服务（无障碍）', sub: '从键盘横滑借用文字键盘后自动切回',
              granted: ok('a11y'), onText: '去授权' }
          ]
        },
        {
          title: '语音与提醒',
          rows: [
            { key: 'mic', title: '麦克风', sub: '键盘与笔记的语音输入',
              granted: ok('mic'), onText: '授予' },
            { key: 'notify', title: '通知', sub: '到期待办提醒',
              granted: ok('notify'), onText: '授予' },
            { key: 'exact', title: '精确提醒', sub: '允许「闹钟和提醒」后不再被系统延迟',
              granted: ok('exact'), onText: '去开启' }
          ]
        },
        {
          title: '存储与后台',
          rows: [
            { key: 'media', title: '照片与视频', sub: '扫描相册里的新截图',
              granted: ok('media'), onText: '授予' },
            { key: 'files', title: '所有文件访问', sub: '导入导出备份、直接读 Download 里的模型目录',
              granted: ok('files'), onText: '授予' },
            { key: 'battery', title: '电池优化豁免', sub: '后台不被冻结，闹钟不被丢掉',
              granted: ok('battery'), onText: '去设置' }
          ]
        }
      ];
    });
    /* 总览：已授予 / 总数。 */
    const granted = computed(() => {
      nat();
      let n = 0;
      const s = state.value;
      for (const k of Object.keys(s)) if (s[k] && s[k].granted) n++;
      return n;
    });
    const total = computed(() => { nat(); return Object.keys(state.value).length; });
    const missing = computed(() => { nat(); return total.value - granted.value; });
    return { H, groups, granted, total, missing };
  },
  template: `
<div class="card">
  <div class="row between" style="margin-top:var(--s0)">
    <div style="flex:1;min-width:0">
      <b>{{ missing === 0 ? '全部已授权' : '还差 ' + missing + ' 项' }}</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">已授权 {{ granted }} / {{ total }}。下面按用途分成三组，逐项点右侧按钮授权；已授权的项会标出来。</div>
    </div>
    <span class="chip" :class="missing === 0 ? 'img' : 'pend'">{{ missing === 0 ? '就绪' : missing + ' 项待授权' }}</span>
  </div>
</div>
<template v-for="g in groups" :key="g.title">
  <div class="pgroup">{{ g.title }}</div>
  <div class="card">
    <div v-for="(r, i) in g.rows" :key="r.key" class="row between"
         :style="i === 0 ? 'margin-top:var(--s0)' : 'margin-top:var(--s2)'">
      <div style="flex:1;min-width:0">
        <b>{{ r.title }}</b>
        <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ r.sub }}</div>
      </div>
      <span v-if="r.granted" class="chip img">已授予</span>
      <button v-else-if="r.key === 'imeOn'" class="btn sm" @click="H.permEnableIme()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'imeDefault'" class="btn sm" @click="H.permDefaultIme()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'a11y'" class="btn sm" @click="H.permA11y()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'mic'" class="btn sm" @click="H.askMic()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'notify'" class="btn sm" @click="H.askNotify()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'exact'" class="btn sm" @click="H.askExact()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'media'" class="btn sm" @click="H.askShotPerm()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'files'" class="btn sm" @click="H.askFiles()">{{ r.onText }}</button>
      <button v-else-if="r.key === 'battery'" class="btn sm" @click="H.askBattery()">{{ r.onText }}</button>
    </div>
  </div>
</template>
<div class="pgroup">说明</div>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">输入法相关的三项是系统层面的授权，app 只能跳转到系统页面由你确认；其余是 Android 运行时权限，点按钮会直接弹系统对话框。撤销授权请到系统设置里对应的条目。</div>
</div>`
};

export default PermissionsView;
