/* 设置 · 键盘设置（新）· 个人词典。
   词条 = 显示文字 + 若干拼写。学过的词在候选里优先出现。

   与旧实现（DictionaryPage）的差别：
   1. 旧页把「导入词条」「从文件导入」「清空」三个动作放在顶部按钮区，列表在下面；
      这里改成搜索框 + 列表 + 底部新增，编辑走行内输入。
   2. 旧页的编辑是 AlertDialog 两个输入框。这里用内联表单，草稿活在模块级 reactive 里，
      重渲染不会丢。
   3. 旧页没有搜索。词条上限 800 条，没有搜索只能靠滚。 */
import { V, Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { dictionaryEntries } from '../keyboardflow.js'

const { computed, inject, reactive } = Vue

/* 新增表单的草稿：受控组件，重渲染必须活下来。 */
const draft = reactive({ text: '', spellings: '' });
const filter = reactive({ q: '' });

export const KeyboardDictionaryView = {
  name: 'KeyboardDictionaryView',
  components: { Ico },
  setup(){
    const H = inject('H');
    const nat = () => V.tick;
    const all = computed(() => { nat(); return dictionaryEntries(); });
    const shown = computed(() => {
      nat();
      const q = (filter.q || '').trim().toLowerCase();
      if (!q) return all.value;
      return all.value.filter(e =>
        String(e.text || '').toLowerCase().includes(q) ||
        (e.spellings || []).some(s => String(s).toLowerCase().includes(q)));
    });
    const counts = computed(() => {
      nat();
      const out = { 中文: 0, 英文: 0, 其他: 0 };
      for (const e of all.value) if (out[e.kind] !== undefined) out[e.kind]++;
      return out;
    });
    const canAdd = computed(() => (draft.text || '').trim().length > 0);
    return { H, all, shown, counts, draft, filter, canAdd };
  },
  template: `
<h2>个人词典</h2>
<div class="pgroup">新增</div>
<div class="card">
  <div style="font-size:var(--fs-xs);color:var(--dim);line-height:1.7;margin-top:var(--s0)">词条是你在键盘上选中过、希望下次优先出现的文字。中文名、英文产品名都行。拼写留空时用文字本身当拼写。</div>
  <label style="margin-top:var(--s3)">显示文字</label>
  <input type="text" v-model="draft.text" placeholder="例如 张三 / Kubernetes">
  <label style="margin-top:var(--s3)">拼写（空格分隔，可留空）</label>
  <input type="text" v-model="draft.spellings" placeholder="例如 zhangsan / k8s">
  <div class="acts">
    <button class="btn pri" :disabled="!canAdd" @click="H.dictAdd(draft.text, draft.spellings)">加入词典</button>
  </div>
</div>
<div class="pgroup">词条 · 共 {{ all.length }} 条</div>
<div class="card">
  <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s0)">中文 {{ counts['中文'] }} · 英文 {{ counts['英文'] }} · 其他 {{ counts['其他'] }}</div>
  <input type="text" v-model="filter.q" placeholder="搜索文字或拼写" style="margin-top:var(--s2)">
  <div v-if="!shown.length" style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s3);line-height:1.7">
    {{ all.length ? '没有匹配的词条。' : '还没有词条。在键盘上选中一个候选词，或在上面手动加入。' }}
  </div>
  <div v-for="e in shown" :key="e.text" class="row between" style="margin-top:var(--s2);align-items:flex-start">
    <div style="flex:1;min-width:0">
      <b>{{ e.text }}</b>
      <span class="chip" style="margin-left:var(--s2)">{{ e.kind }}</span>
      <div style="font-size:var(--fs-xs);color:var(--dim);margin-top:var(--s1);word-break:break-all">
        {{ (e.spellings || []).join(' · ') || '无拼写' }} · 用过 {{ e.count }} 次
      </div>
    </div>
    <button class="btn sm gh" @click="H.dictDelete(e.text)">删除</button>
  </div>
  <div class="acts" v-if="all.length"><button class="btn gh" @click="H.dictClear()">清空全部词条</button></div>
  <div style="margin-top:var(--s3);font-size:var(--fs-xs);color:var(--dim);line-height:1.7">清空词条不会清掉键盘的学习记录。如果某个词是键盘自己学歪的（例如打 cd 按空格却变成 cdc），删了词条它还会再学回来，需要用下面这个按钮清掉学习记录。</div>
  <div class="acts"><button class="btn gh" @click="H.clearLearnedWords()">清除学习记录</button></div>
</div>
<div class="pgroup">说明</div>
<div class="card">
  <div class="body" style="margin-top:var(--s0);line-height:1.8">· 词条只存在本机，不上传。<br>· 上限 800 条，超出后按使用次数与最近使用时间淘汰。<br>· 引擎给出的候选与词典命中同时存在时，词典命中优先，但不会替换引擎的正常联想。<br>· 导入导出走「记事本 → 备份与数据」，与笔记一起打包。</div>
</div>`
};

export default KeyboardDictionaryView;
