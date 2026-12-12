/* 「关于」页（设置首页第四模块）：版本与构建信息 ＋ 运行诊断。版本号优先读 Android 桥的
   PackageInfo（装的是哪一版就是哪一版）；浏览器 / 测试环境没有桥时退回 build.json 的 version。
   2026-12-12 四模块重排：运行诊断（运行详情 / 日志 / AI 调用记录）从设置长列表搬进来。
   诊断留一个「来源」维度：现在只有笔记一个来源，键盘诊断将来接进来就是多一行，结构不动。 */
import { Vue } from '../vue.js'
import { StatsLi, StatsRunCard } from '../components/blocks.js'

const { computed, inject, onMounted, ref } = Vue

function callAndroid(name){
  try {
    if (window.Android && typeof window.Android[name] === 'function') return window.Android[name]()
  } catch (e) { }
  return ''
}

export const AboutSheetView = {
  name: 'AboutSheetView',
  components: { StatsLi, StatsRunCard },
  setup(){
    const H = inject('H');
    const nativeVersion = ref(callAndroid('appVersion'))
    const nativeCode = ref(callAndroid('appVersionCode'))
    const build = ref((window.__enote && window.__enote.build) || null)
    const version = computed(() => nativeVersion.value || (build.value && build.value.version) || '—')
    const versionCode = computed(() => nativeCode.value || (build.value && build.value.versionCode) || '')
    const builtAt = computed(() => {
      const t = build.value && build.value.builtAt
      if (!t) return ''
      const d = new Date(t)
      return isNaN(d) ? t : d.toLocaleString()
    })
    const i = computed(() => ({ ...H.S.info }))
    onMounted(async () => {
      if (!window.__enote || !window.__enote.buildReady) return
      try { build.value = await window.__enote.buildReady } catch (e) { }
    })
    return { H, i, version, versionCode, build, builtAt }
  },
  template: `
<div class="about-page">
  <div class="about-brand"><img src="/icon.png" alt=""><h2>懒得记</h2><p>分享即笔记</p></div>
  <div class="card">
    <div class="kv"><span>版本</span><span>v{{ version }}</span></div>
    <div class="kv" v-if="versionCode"><span>版本代码</span><span>{{ versionCode }}</span></div>
    <div class="kv" v-if="build && build.sha"><span>构建</span><span>{{ build.sha }}</span></div>
    <div class="kv" v-if="builtAt"><span>构建时间</span><span>{{ builtAt }}</span></div>
  </div>
  <div class="pgroup">运行诊断 · 来源：笔记</div>
  <div class="card mine-actions">
    <stats-run-card :i="i"/>
    <stats-li icon="file-text" title="运行日志" @go="H.showLog()"/>
    <stats-li icon="sparkle" title="AI 调用记录" @go="H.showDebug()"/>
  </div>
  <div class="body" style="margin-top:var(--s3);font-size:var(--fs-sm);color:var(--dim)">键盘的运行诊断接入后在这里多一行来源，结构与开关不变。</div>
</div>`
}
