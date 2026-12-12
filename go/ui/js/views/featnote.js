/* 设置 · 功能/笔记子模块（四模块重排，2026-12-12）：笔记产品自己的设置与外观——
   外观、提醒、采集、截图捕获、备份与数据、用法说明。从 views/settings.js 的对应
   分组整体搬来，内容不变。开在第二层弹层（subSheetVue）；从功能页进来时它顶替功能页，
   关闭后回设置首页。

   闸门⑮ 组件名单：
   components: { Ico, KvRow, StatsLi } */
import { V, Vue } from '../vue.js'
import { Ico, KvRow } from '../components/leaf.js'
import { StatsLi } from '../components/blocks.js'

const { computed, inject } = Vue

export const NoteFeatSheetView = {
  name: 'NoteFeatSheetView',
  components: { Ico, KvRow, StatsLi },
  setup(){
    const H = inject('H');
    /* 通知权限是 Android 桥的「拉」式接口：V.tick 是纪元号，显式读它才重算。 */
    const nat = () => V.tick.v;
    const notifyGranted = computed(() => { nat(); return H.notifyGranted() });
    const notifyBtnCls = computed(() => { nat(); return `btn sm ${H.notifyGranted() ? 'gh' : ''}` });
    const notifyBtnText = computed(() => { nat(); return H.notifyGranted() ? '已开启' : '开启通知' });
    const themes = computed(function(){
      var cur = H.S.settings.theme || 'light';
      var label = { light: '亮色', dark: '暗色', auto: '跟随系统' };
      return ['light', 'dark', 'auto'].map(function(m){
        return {
          m: m, cls: m === cur ? 'on' : '', label: label[m],
          icon: {light:'sun', dark:'moon', auto:'monitor'}[m]
        };
      });
    });
    /* 截图捕获三行的副标题：三处都是「权限/开关没到位时说什么」 */
    const shotSubs = computed(function(){
      var sf = H.SHOTFLAGS || {};
      return {
        folders: sf.enabled ? `${sf.folders || 0} 个 · 点这里增删` : '未开启 · 点这里开始',
        scan: sf.granted ? '只看上次之后的新图' : '需要先允许读取照片',
        staged: `当前 ${H.S.info?.shot || 0} 张待整理`
      };
    });
    return { H, notifyGranted, notifyBtnCls, notifyBtnText, themes, shotSubs };
  },
  template: `
<div class="pgroup">外观</div>
<div class="card"><div class="seg" style="margin-top:var(--s0)"><button v-for="t in themes" :key="t.m" :class="t.cls" @click="H.setTheme(t.m)"><ico :n="t.icon"/>{{ t.label }}</button></div><div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">默认亮色；选「跟随系统」时随手机夜间模式切换，状态栏与导航栏同步变色</div></div>
<div class="pgroup">提醒</div>
<div class="card">
  <div class="row between" style="margin-top:var(--s0)"><div><b>到期待办提醒</b><div style="font-size:var(--fs-xs);color:var(--dim)" v-if="notifyGranted">已排定 {{ H.remindPending }} 条 · 按系统闹钟登记，尽量不被后台清理</div><div style="font-size:var(--fs-xs);color:var(--dim)" v-else>需要通知权限 · 开启后到期前 15 分钟用系统通知提醒</div></div>
  <button :class="notifyBtnCls" @click="H.askNotify()">{{ notifyBtnText }}</button></div>
  <div class="row between" style="margin-top:var(--s2)"><div><b>测试通知</b><div style="font-size:var(--fs-xs);color:var(--dim)">立即发 / 5 秒后发（回桌面看横幅）</div></div>
  <div class="acts" style="margin:0"><button class="btn sm" @click="H.testNotify()">立即</button><button class="btn sm" @click="H.testNotifyDelayed()">5 秒后</button></div></div>
  <div class="row between" style="margin-top:var(--s2)"><div><b>系统通知设置</b><div style="font-size:var(--fs-xs);color:var(--dim)">vivo 的“横幅 / 重要通知”开关在这里</div></div>
  <button class="btn sm" @click="H.openNotifySettings()">去设置</button></div>
  <div class="row between" style="margin-top:var(--s2)" v-if="!H.exactGranted()"><div><b>精确提醒</b><div style="font-size:var(--fs-xs);color:var(--dim)">允许「闹钟和提醒」后不再被系统延迟</div></div>
  <button class="btn sm" @click="H.askExact()">去开启</button></div>
</div>
<div class="pgroup">采集</div><div class="card"><kv-row k="剪贴板暂存" v="前台自动 + 顶栏按钮手动" vstyle="color:var(--acc2)"/><div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">打开 app 时自动暂存剪贴板里的文字；在别的 app 复制后切回「懒得记」即可看到，顶栏剪贴板按钮也可以随时手动收一条。Android 10+ 只允许有焦点的窗口读剪贴板，刚点通知进来时系统会拒读，app 会等拿到焦点重试。点「解析」才发到大模型，之前内容不会离开本机。</div></div>
<div class="pgroup">截图捕获</div>
<div class="card mine-actions">
  <stats-li icon="folder" title="监控文件夹" :sub="shotSubs.folders" @go="H.folderSheet()"/>
  <stats-li icon="image" title="截图暂存" :sub="shotSubs.staged" @go="H.shotSheet()"/>
  <stats-li icon="refresh" title="扫描新截图" :sub="shotSubs.scan" @go="H.scanShotsNow()"/>
  <stats-li icon="calendar" title="扫描最近 7 天" sub="自动跳过已收集的截图" @go="H.rescanShots(7)"/>
  <stats-li icon="trash" title="清空截图暂存" sub="保留系统相册里的原图" danger @go="H.clearShots()"/>
</div>
<div class="pgroup">备份与数据</div>
<div class="card mine-actions">
  <stats-li icon="download" title="导出 JSON" sub="备份笔记、待办与附件信息" @go="H.exportJSON()"/>
  <stats-li icon="inbox" title="导入 JSON" sub="从下载目录选择备份，保留已有笔记" @go="H.importJSON()"/>
  <stats-li icon="trash" title="清空笔记与附件" sub="同时删除笔记内的待办" danger @go="H.clearAllNotes()"/>
</div>
<div class="pgroup">用法</div><div class="card"><div class="body" style="margin-top:var(--s0)">· 在微信 / 浏览器 / 相册里点「分享」→ 选 懒得记<br>· 文字直接发给模型；图片先在本机用离线 OCR 识别成文字，再发给模型（图片不出门）<br>· 模型返回 JSON：标题、正文、标签、待办（含到期时间）<br>· 底部 ＋ 可手动记文字或选图片；返回键先关面板，再回笔记页</div></div>`
};

export default NoteFeatSheetView;