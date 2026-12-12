/* 设置首页（2026-12-12 四模块重排）。设置弹层的根不再是长滚动列表，而是四个模块入口：
   引擎与模型（views/ai.js）/ 后台运行（views/bg.js）/ 功能（views/feat.js，下设笔记与
   输入法两个子模块）/ 关于（views/about.js，版本与运行诊断）。各模块的控制在自己的
   第二层弹层里（subSheetVue），功能 = 可扩展注册表：新模块在 feat.js 加一行。

   沿用的坑（前面几步踩过、写在这里省得再踩）：
   1) 读模块状态一律 computed()：S 是 reactive 的，整包赋值 refresh() 会让裸读失效。
   2) 模板里用原始值 + {{ }}；一个元素里只放一个 {{ }}（两个插值 = 两个文本节点，
      VDIFF 序列化器 trim 后拼会丢空格）。
   3) 模板里用 H.xxx 的组件必须在 setup() 返回里暴露 H（闸门⑮ 强制）。
   4) class 用拼接，不用「静态 class + 对象语法」。

   闸门⑮ 每个文件只取第一处 components 注册表当整份文件的名单：
   components: { StatsLi } */
import { V, Vue } from '../vue.js'
import { StatsLi } from '../components/blocks.js'

const { computed, inject } = Vue

export const SettingsSheetView = {
  name: 'SettingsSheetView',
  components: { StatsLi },
  setup(){
    const H = inject('H');
    /* 后台运行行的副标题：常驻与电池优化的即时状态（Android 桥是「拉」式接口，
       靠 V.tick 纪元号让 computed 在 onAppResume 后重算）。 */
    const nat = () => V.tick.v;
    const keepSub = computed(() => {
      nat();
      if (!H.keepAliveOn()) return '关闭 · 只在打开 app 时可靠';
      return H.batteryIgnoring() ? '已开启 · 已豁免电池优化' : '已开启 · 建议再豁免电池优化';
    });
    return { H, keepSub };
  },
  template: `
<div class="card mine-actions" style="margin-top:var(--s0)">
  <stats-li icon="chip" title="引擎与模型" sub="文字识别 · 语音 · 端侧与在线大语言模型" @go="H.aiSheet()"/>
  <stats-li icon="bolt" title="后台运行" :sub="keepSub" @go="H.bgSheet()"/>
  <stats-li icon="grid" title="功能" sub="笔记与输入法各自的设置" @go="H.featSheet()"/>
  <stats-li icon="info" title="关于" sub="版本信息与运行诊断" @go="H.aboutSheet()"/>
</div>
<div class="body" style="margin-top:var(--s2);font-size:var(--fs-xs);color:var(--dim)">笔记、待办、附件与剪贴板暂存都保存在本机；只有主动解析的文本会发给模型，图片与语音先在本机离线识别成文字。</div>`
};

export default SettingsSheetView;