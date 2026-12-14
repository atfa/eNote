/* 长任务横幅：本机 OCR 正在跑的时候挂在顶栏下面的一条提示。
   为什么是横幅而不是浮层：AI 解析阶段的进度由列表卡片上的「排队中 / AI 解析中」承担，
   同一屏再叠一个浮层说的是同一件事；真正没有替代的只有 OCR 那段——那时笔记还没建出来，
   列表里什么都看不到。所以横幅只在 OCR 期间出现，文案带「第 i / n 张」。
   为什么在 body 级：截图导入与「记一笔」选图片走的是同一套 OCR，两条入口共用这一个横幅，
   而截图弹层会先关掉。

   闸门⑮ 组件名单：
   components: { Ico } */
import { Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'

const { computed, inject } = Vue

export const TaskBanner = {
  name: 'TaskBanner',
  components: { Ico },
  setup(){
    const H = inject('H');
    /* 快照而不是返回容器本身：SHOTTASK 是逐键改的（secs 每秒 +1），返回同一个 proxy
       会被 Vue 判成「值没变」而不重渲染。 */
    return { H, T: computed(() => ({ ...H.SHOTTASK })) };
  },
  template: `
<div class="taskbar" id="taskBar" v-if="T.on">
  <span class="taskrw"></span>
  <div class="tasktx">
    <b>{{ T.text }}</b>
    <span class="tasksub">已用 {{ T.secs }}s · 请勿锁屏或离开，完成后自动收起</span>
  </div>
</div>`
};

export default TaskBanner;
