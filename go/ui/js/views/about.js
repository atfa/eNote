/* 「关于」页（设置 → 关于）：显示 app 名称、安装包版本号与构建信息。
   版本号优先读 Android 桥的 PackageInfo（装的是哪一版就是哪一版）；
   浏览器 / 测试环境没有桥时退回 build.json 里的 version。 */
import { Vue } from '../vue.js'

const { computed, onMounted, ref } = Vue

function callAndroid(name){
  try {
    if (window.Android && typeof window.Android[name] === 'function') return window.Android[name]()
  } catch (e) { }
  return ''
}

export const AboutSheetView = {
  name: 'AboutSheetView',
  setup(){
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
    onMounted(async () => {
      if (!window.__enote || !window.__enote.buildReady) return
      try { build.value = await window.__enote.buildReady } catch (e) { }
    })
    return { version, versionCode, build, builtAt }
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
  <div class="body" style="margin-top:var(--s3);font-size:var(--fs-sm);color:var(--dim)">笔记、待办、附件与剪贴板暂存都保存在本机；只有你主动解析的文本会发给模型。图片与语音先在本机离线识别成文字。</div>
</div>`
}
