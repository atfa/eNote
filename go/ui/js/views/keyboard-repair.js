/* 设置 · 键盘设置（新）· 拼音纠错。
   五项开关与旧实现一一对应，文案保留（每个都带具体例子，比抽象描述有用）。
   新增：顶部一行总开关状态说明，因为「两处邻键」依赖「邻键替换」，旧实现没写清。 */
import { V, Vue } from '../vue.js'
import { keyboardFlags } from '../keyboardflow.js'

const { computed, inject } = Vue

const REPAIRS = [
  { key: 'repairTranspose', title: '相邻换位', sub: '把相邻两个字母的顺序倒回来，例如 nihoa → nihao；只尝试相邻位置，不重排整串。' },
  { key: 'repairDelete', title: '多打删字', sub: '删掉多按的一个字母，例如 niihao → nihao、nixhao → nihao；连续重复按键会优先尝试。' },
  { key: 'repairInsert', title: '漏打补字', sub: '在缺少字母的位置补一个字母，例如 niho → nihao；只在完整拼音仍可切分或原串解不通时尝试。' },
  { key: 'repairSubstitute', title: '邻键替换', sub: '把一个字母换成键盘相邻键。解不通时如 vhang → chang；已能切分时只在该音节内换字母，如 buhaiyisi → buhaoyisi。' },
  { key: 'repairCombined', title: '两处邻键', sub: '在首处邻键修好后再修后一个音节的声母，例如 vhangniang → changjiang。' }
]

export const KeyboardRepairView = {
  name: 'KeyboardRepairView',
  components: {},
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const flags = computed(() => { nat(); return keyboardFlags(); });
    /* 每项的开关态与类名都从同一份 flags 算，避免模板里重复读桥。 */
    const rows = computed(() => {
      nat();
      const f = flags.value;
      return REPAIRS.map(r => ({
        key: r.key, title: r.title, sub: r.sub,
        on: !!f[r.key], cls: `sw${f[r.key] ? ' on' : ''}`
      }));
    });
    /* 「两处邻键」依赖「邻键替换」：单独开它不会生效，这一点旧实现只在说明里含糊提过。 */
    const combinedOrphan = computed(() => {
      nat();
      const f = flags.value;
      return !!f.repairCombined && !f.repairSubstitute;
    });
    return { H, rows, combinedOrphan };
  },
  template: `
<h2>拼音纠错</h2>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">打字时按这些规则尝试把打错的拼音串修回可切分的状态。全部关闭时不做任何尝试，原串直接当候选。</div>
</div>
<div class="pgroup">规则</div>
<div class="card">
  <div v-for="(r, i) in rows" :key="r.key" class="row between" :style="i === 0 ? 'margin-top:var(--s0)' : 'margin-top:var(--s2)'">
    <div style="flex:1;min-width:0">
      <b>{{ r.title }}</b>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);line-height:1.6">{{ r.sub }}</div>
    </div>
    <van-switch :class="r.cls" :model-value="r.on" @update:model-value="H.setKeyboardFlag(r.key, $event)"/>
  </div>
</div>
<div v-if="combinedOrphan" class="pgroup">提醒</div>
<div v-if="combinedOrphan" class="card">
  <div class="errbox" style="margin-top:var(--s0)">「两处邻键」需要同时开启「邻键替换」才生效。现在只开了它自己。</div>
  <div class="acts"><button class="btn" @click="H.setKeyboardFlag('repairSubstitute', true)">顺带开启邻键替换</button></div>
</div>`
};

export default KeyboardRepairView;
