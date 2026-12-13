/* 设置首页（2026-12-12 二级重排）。设置弹层的根是四个一级入口：
   引擎与模型（views/ai.js）/ 记事本（views/featnote.js）/ 输入法（views/imeset.js）/
   关于（views/about.js）。

   这一版把「功能」拆开了：输入法是这个 app 的另一半（拼音键盘、内嵌语音、离线润色），
   与笔记设置共用入口会让两套产品挤在一个名字下面。拆走后「功能」剩下的全是笔记自己的
   事，于是改名「记事本」，并且不再保留中间那一层——点进去直接是完整笔记设置，主题从
   三次点击降到两次。「后台运行」原来单独占一个一级入口却只有一个开关，现在并进记事本
   的「后台」分组。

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

/* 「输入法」这一行指向键盘自己的原生设置页（SettingsActivity），是旧版本的入口。
   新版键盘设置已经全部搬进 WebView（下面那一行「键盘设置」），两个入口并存会让人不知道
   点哪个。先只从界面隐藏：openImePage / imeOn / imeSelected 与 imesetflow.js 的代码
   一并不动，等新版稳定后再整条删除（连同这个常量与 imeSub）。 */
const SHOW_IME_ENTRY = false;

export const SettingsSheetView = {
  name: 'SettingsSheetView',
  components: { StatsLi },
  setup(){
    const H = inject('H');
    /* 输入法行的副标题：开关与默认键盘的即时状态（computed 才会被追踪，闸门要求）。
       Android 桥是「拉」式接口，靠 V.tick 纪元号让 computed 在 onAppResume 后重算。 */
    const nat = () => V.tick;
    const imeSub = computed(() => {
      nat();
      if (!H.imeOn()) return '未开启 · 打开键盘设置去启用';
      return H.imeSelected() ? '系统默认键盘'
                             : '已开启未设默认 · 打开键盘设置去设默认';
    });
    return { H, imeSub, showIme: SHOW_IME_ENTRY };
  },
  template: `
<div class="card mine-actions" style="margin-top:var(--s0)">
  <stats-li icon="chip" title="引擎与模型" sub="文字识别 · 语音 · 端侧与在线大语言模型" @go="H.aiSheet()"/>
  <stats-li icon="note" title="记事本" sub="外观 · 提醒与后台 · 采集截图 · 备份" @go="H.featNoteSheet()"/>
  <!-- 旧版本入口，先隐藏（见 SHOW_IME_ENTRY） -->
  <stats-li v-if="showIme" icon="keyboard" title="输入法" :sub="imeSub" @go="H.openImePage()"/>
  <stats-li icon="grid" title="键盘设置" sub="外观 · 键位 · 符号 · 词典 · 纠错 · 润色" @go="H.keyboardSheet()"/>
  <stats-li icon="check-circle" title="权限" sub="输入法 · 语音与提醒 · 存储与后台" @go="H.permissionsSheet()"/>
  <stats-li icon="info" title="关于" sub="版本信息与运行诊断" @go="H.aboutSheet()"/>
</div>
<div class="body" style="margin-top:var(--s2);font-size:var(--fs-xs);color:var(--dim)">笔记、待办、附件与剪贴板暂存都保存在本机；只有主动解析的文本会发给模型，图片与语音先在本机离线识别成文字。</div>`
};

export default SettingsSheetView;
