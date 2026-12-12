/* 设置 · 功能/通用子模块：整个 app 共用的项，目前是主题（外观）。笔记与输入法各自
   独有的设置留在它们自己的子模块里——主题属于整个 app，放在笔记下面会让人以为它只管笔记。
   以后再有全局项（语言、字号、默认首页之类）加在这一页，不加在笔记页。

   闸门⑮ 组件名单：
   components: { Ico } */
import { Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'

const { computed, inject } = Vue

export const GeneralSheetView = {
  name: 'GeneralSheetView',
  components: { Ico },
  setup(){
    const H = inject('H');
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
    return { H, themes };
  },
  template: `
<div class="pgroup">外观</div>
<div class="card"><div class="seg" style="margin-top:var(--s0)"><button v-for="t in themes" :key="t.m" :class="t.cls" @click="H.setTheme(t.m)"><ico :n="t.icon"/>{{ t.label }}</button></div><div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s2)">默认亮色；选「跟随系统」时随手机夜间模式切换，状态栏与导航栏同步变色。设置页、输入法设置页与键盘跟随同一项。</div></div>`
};

export default GeneralSheetView;
