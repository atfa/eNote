/* 共享视图组件（S3）。

   模式模板（步骤 6/7/9/10 照抄）：
   1. 结构（循环、条件、卡片骨架）写在 Vue 模板里；
   2. 叶子片段（图标、chip、meta、关键信息、卡片里的紧凑待办行）是 components/leaf.js 里的
      真组件（步骤 16）：结构在模板里看得见、事件走 @click，不再经 v-html 插字符串；
   3. 组件不持有数据，只通过宿主接口 H 读模块状态；
   4. 组件不接 tick prop（步骤 17l 删掉了这条管道）：状态是 reactive 的，computed 读到谁
      就订阅谁；父组件重渲染时 props 变了子组件才跟着重渲染 —— 这正是想要的语义。
   5. 事件用 @click 绑宿主方法，事件对象用 $event。
   6. H 不是全量的（步骤 17m）：每个 app 只拿到它那棵组件树读得到的那些 key，表在 app.js
      的 HOST_KEYS。模板里新写一个 H.xxx 必须同时把 xxx 加进对应 app 那一行，闸门⑮ 会红：
      「HOST_KEYS['view:notes'] 少了 xxx（运行时是 undefined、那一片渲染成空）」。

   类名冻结（D15）：模板产出的 class 与迁移前逐字相同，
   tools/ui_test.js 的闸门 + 签名段 + test.sh 的 class 断言是硬验收
   （步骤 11 已删掉遗留字符串渲染器，「与它逐字相同」的基准没了，类名契约改由这些静态断言守）。

   闸门⑮ 每个文件只取第一处 components 注册表当整份文件的名单，StripBar 是第一个组件、
   它只用得到 <ico>，所以全量名单写在下面这行注释里（运行时各组件注册自己用到的那些）。
   components: { Ico, EmptyState, NoteMeta, NoteHits, NoteFacts, NoteRow, TodoRowCompact } */

import { Vue } from './vue.js'
import { attachmentKind } from './filesflow.js'
const { computed, inject } = Vue
// 基础组件 <empty-state> 归 Tony（owner 见文件头注释），在这里统一注册。
import { EmptyState } from './components/empty-state.js'
/* 步骤 16：叶子片段（图标 / chip / meta / 关键信息 / 紧凑待办行）从 app.js 的 HTML 字符串
   函数翻成真组件，v-html 在这里清零。 */
import { Ico, NoteMeta, NoteHits, NoteFacts, TodoRowCompact } from './components/leaf.js'
export { EmptyState, Ico, NoteMeta, NoteHits, NoteFacts, TodoRowCompact }

/* 本文件的 computed 全部裸写（真依赖追踪）：读到的模块状态都是 reactive 的。
   返容器本身是陷阱（FileStrip 的 i 就是浅拷贝），见 vue.js 头部两条契约。 */

export const StripBar = {
  name: 'StripBar',
  setup(){
    const H = inject('H');
    /* 返回容器本身是陷阱：S.info 是原地改键的 reactive 对象，computed 每次返回同一个
       proxy，Vue 判定「值没变」就不重渲染。返回快照。 */
    return { H, i: computed(() => ({ ...H.S.info })) }
  },
  components: { Ico },
  template: `
<div class="metrics">
  <div class="m"><b>{{ i.open || 0 }}</b><span><ico n="check-square" cls="s"/>待办</span></div>
  <div class="m" :class="{hot: i.overdue}"><b>{{ i.overdue || 0 }}</b><span><ico n="alert" cls="s"/>逾期</span></div>
  <div class="m"><b>{{ i.notes || 0 }}</b><span><ico n="note" cls="s"/>笔记</span></div>
</div>`
}

export const MissedBanner = {
  name: 'MissedBanner',
  setup(){
    const H = inject('H');
    const m = computed(() => H.MISSED)
    const more = computed(() => m.value && m.value.count > (m.value.items || []).length)
    const sub = computed(() => {
      const v = m.value
      return more.value ? '只列出最早到点的 ' + (v.items || []).length + ' 条'
                        : '你不在的时候到点了，闹钟可能没响'
    })
    return { H, m, sub }
  },
  components: { Ico },
  template: `
<div class="missed" v-if="m && m.count" @click="H.missedSheet()">
  <span class="mi"><ico n="bell"/></span>
  <div style="flex:1;min-width:0"><b>错过 {{ m.count }} 条提醒</b><div class="cbsub">{{ sub }}</div></div>
  <span class="cbar">查看 ›</span>
</div>`
}

/* 截图横幅的四种状态（有截图 / 未开启 / 缺权限 / 没选目录），判定顺序与遗留 shotBanner() 一致 */
export const ShotBanner = {
  name: 'ShotBanner',
  setup(){
    const H = inject('H');
    const kind = computed(() => {
      const n = (H.S.info && H.S.info.shot) || 0
      if (n > 0) return 'found'
      const f = H.SHOTFLAGS || {}
      if (!f.enabled) return 'off'
      if (!f.granted) return 'perm'
      if (!f.folders) return 'nofolder'
      return ''
    })
    const text = computed(() => {
      const n = (H.S.info && H.S.info.shot) || 0
      switch (kind.value){
        case 'found':    return { b: '发现 ' + (n >= 50 ? '50+' : n) + ' 张新截图',
                                  s: '点开勾选：可以合并成一条笔记，也可以各存一条', c: '整理 ›', go: 'shotSheet' }
        case 'off':      return { b: '自动收集截图', s: '选几个文件夹盯着，新截图自动变成笔记', c: '开启 ›', go: 'shotSetup' }
        case 'perm':     return { b: '需要允许读取照片', s: '不给权限就发现不了新截图（只读，不上传）', c: '去授权 ›', go: 'askShotPerm' }
        case 'nofolder': return { b: '还没选监控文件夹', s: '至少选一个目录（默认会勾上截图目录）', c: '去选择 ›', go: 'folderSheet' }
      }
      return null
    })
    return { H, text }
  },
  components: { Ico },
  template: `
<div class="shotbanner" v-if="text" @click="H.shotGo(text.go)">
  <span class="si"><ico :n="text.go === 'perm' ? 'alert' : text.go === 'nofolder' ? 'folder' : 'image'"/></span>
  <div style="flex:1;min-width:0"><b>{{ text.b }}</b><div class="cbsub">{{ text.s }}</div></div>
  <span class="cbar">{{ text.c }}</span>
</div>`
}

export const ClipBanner = {
  name: 'ClipBanner',
  setup(){
    const H = inject('H');
    const n = computed(() => (H.S.info && H.S.info.clip) || 0)
    const hint = computed(() => !n.value && H.clipHint())
    return { H, n, hint }
  },
  components: { Ico },
  template: `
<div class="clipbanner" v-if="n" @click="H.clipSheet()"><ico n="clipboard"/>
  <div style="flex:1"><b>剪贴板暂存 {{ n }} 条</b><div class="cbsub">复制的内容已留在这里，点开勾选再处理</div></div>
  <span class="cbar">整理 ›</span></div>
<div class="clipbanner" v-else-if="hint" @click="H.importClip()"><ico n="clipboard"/>
  <div style="flex:1"><b>剪贴板刚有更新</b><div class="cbsub">系统不让后台读，点这里收进暂存</div></div>
  <span class="cbar">收进来 ›</span></div>`
}

/* 首页的紧凑笔记行：只画标题 + 关键信息，点开进全屏详情页。
   左划露出删除按钮；第一次点只变成「确认删除」，第二次点才真的删（两步防误触）。
   SWIPE 是模块级状态：同一时间只允许一行滑开，滚回顶部/刷新也不会把别的行留在半开态。 */
const SWIPE = Vue.reactive({ id: '', dx: 0, confirm: '' });
const SWIPE_MAX = 88;
export const NoteRow = {
  name: 'NoteRow',
  components: { Ico, NoteMeta },
  props: ['n', 'k'],
  setup(props){
    const H = inject('H');
    const dragging = Vue.ref(false);
    const touch = { x: 0, y: 0, base: 0, moved: false, scroll: false, on: false };
    const savedFile = computed(() => ['manual-file', 'share-file'].includes(props.n.source)
      && props.n.status !== 'error');
    const facts = computed(() => (props.n.facts || []).slice(0, 3));
    // 与 NoteFacts 同一规则：ISO 日期的 T 分隔符只在展示层转成空格。
    const fmt = s => String(s || '').replace(/(\d{4}-\d{2}-\d{2})T(\d{2}:\d{2})/g, '$1 $2');
    const preview = computed(() => {
      if (facts.value.length) return '';
      const text = String((savedFile.value ? props.n.description : props.n.content) || '')
        .replace(/\s+/g, ' ').trim();
      return text.length > 70 ? text.slice(0, 70) + '…' : text;
    });
    const offset = computed(() => SWIPE.id === props.n.id ? SWIPE.dx : 0);
    const swiped = computed(() => SWIPE.id === props.n.id && SWIPE.dx < 0);
    const confirm = computed(() => SWIPE.confirm === props.n.id);
    function closeSwipe(){ SWIPE.id = ''; SWIPE.dx = 0; SWIPE.confirm = '' }
    function down(e){
      const t = e.touches && e.touches[0];
      if(!t) return;
      touch.x = t.clientX; touch.y = t.clientY;
      touch.base = SWIPE.id === props.n.id ? SWIPE.dx : 0;
      touch.moved = false; touch.scroll = false; touch.on = true;
    }
    function move(e){
      if(!touch.on) return;
      const t = e.touches && e.touches[0];
      if(!t) return;
      const dx = t.clientX - touch.x, dy = t.clientY - touch.y;
      if(!touch.moved && !touch.scroll){
        if(Math.abs(dy) > 8 && Math.abs(dy) > Math.abs(dx)){ touch.scroll = true; touch.on = false; dragging.value = false; return }
        if(Math.abs(dx) > 8 && Math.abs(dx) > Math.abs(dy)){ touch.moved = true; dragging.value = true }
      }
      if(!touch.moved) return;
      if(e.cancelable) e.preventDefault();
      let x = touch.base + dx;
      if(x > 0) x = 0;
      if(x < -SWIPE_MAX) x = -SWIPE_MAX;
      SWIPE.id = props.n.id; SWIPE.dx = x;
      if(x === 0 && SWIPE.confirm === props.n.id) SWIPE.confirm = '';
    }
    function up(){
      if(!touch.on){ dragging.value = false; return }
      touch.on = false; dragging.value = false;
      if(touch.scroll) return;
      if(SWIPE.id !== props.n.id) return;
      if(SWIPE.dx <= -40){ SWIPE.dx = -SWIPE_MAX }
      else closeSwipe();
    }
    function tap(){
      if(touch.moved){ touch.moved = false; return }
      if(touch.scroll){ touch.scroll = false; return }
      if(swiped.value){ closeSwipe(); return }
      H.openNoteDetail(props.n.id);
    }
    function askDelete(){
      if(SWIPE.confirm === props.n.id){
        SWIPE.confirm = '';
        closeSwipe();
        H.deleteNoteNow(props.n.id);
        return;
      }
      SWIPE.id = props.n.id; SWIPE.dx = -SWIPE_MAX;
      SWIPE.confirm = props.n.id;
    }
    return { H, savedFile, facts, fmt, preview, offset, swiped, confirm, dragging,
             down, move, up, tap, askDelete,
             idx: computed(() => Math.min(props.k || 0, 8)),
             ec: computed(() => H.enterCls('n' + props.n.id)) }
  },
  template: `
<div class="card note-row" :class="ec" :id="'n'+n.id" :style="'--i:'+idx">
  <button type="button" class="note-del" :class="{confirm: confirm}" @click.stop="askDelete">{{ confirm ? '确认删除' : '删除' }}</button>
  <div class="note-swipe" :class="{drag: dragging}" :style="{transform:'translateX('+offset+'px)'}"
       @touchstart="down" @touchmove="move" @touchend="up" @touchcancel="up" @click="tap">
    <div class="row between note-card-head"><p class="t">{{ n.title || '未命名笔记' }}</p><ico n="chev" cls="s"/></div>
    <div class="meta"><note-meta :n="n" :hide-status="savedFile" :compact="true"/></div>
    <div class="nfacts" v-if="facts.length"><span class="nf" v-for="(f, ki) in facts" :key="ki"><b>{{ f.q }}</b>{{ fmt(f.a) }}</span></div>
    <div class="npreview" v-else-if="preview">{{ preview }}</div>
  </div>
</div>`
}

export const NoteCard = {
  name: 'NoteCard',
  components: { Ico, NoteMeta, NoteHits, NoteFacts, TodoRowCompact },
  props: ['n', 'k'],
  setup(props){
    const H = inject('H');
    const exp = computed(() => !!H.open[props.n.id])
    // 外层 .hits / .facts 只在有内容时存在（原来是 v-if="H.whereHTML(n)"），
    // 判空条件跟着搬进来，渲染函数与组件里的 v-if 用同一个表达式。
    const hits = computed(() => {
      const w = H.SR.where && H.SR.where[props.n.id]
      return !!(w && w.length)
    })
    const attachments = computed(() => props.n.attachments || [])
    const singleAttachment = computed(() => {
      if (attachments.value.length !== 1) return null;
      const attachment = attachments.value[0];
      const kind = attachmentKind(attachment);
      const icon = kind === 'image' ? 'eye' : kind === 'audio' ? 'play' : 'clip';
      const action = kind === 'image' ? '查看图片' : kind === 'audio' ? '播放音频' : '打开附件';
      return { attachment, icon, action, label: attachment.name ? action + '：' + attachment.name : action };
    })
    const fileNote = computed(() => ['manual-file', 'share-file'].includes(props.n.source))
    const savedFile = computed(() => fileNote.value && props.n.status !== 'error')
    const audio = computed(() => attachments.value.some(a => a.role === 'original' && attachmentKind(a) === 'audio'))
    const todos = computed(() => props.n.todos || [])
    return { H, exp, hits, attachments, singleAttachment, fileNote, savedFile, audio, todos,
             idx: computed(() => Math.min(props.k || 0, 8)),
             body: computed(() => savedFile.value ? (props.n.description || '') : (props.n.content || '(无正文)')),
             ec: computed(() => H.enterCls('n' + props.n.id)) }
  },
  template: `
<div class="card" :class="ec" :id="'n'+n.id" :style="'--i:'+idx">
  <div class="row between note-card-head">
    <p class="t">{{ n.title || '未命名笔记' }}</p>
  </div>
  <div class="meta"><note-meta :n="n" :hide-status="savedFile"/></div>
  <div class="hits" v-if="hits"><note-hits :n="n"/></div>
  <img class="thumb" v-if="n.imagePath" :src="'/img?id='+n.id">
  <note-facts :n="n"/>
  <div v-if="body" class="body" :class="{clamp: !exp}" v-text="body"></div>
  <div class="errbox" v-if="n.error && !savedFile" v-text="n.error"></div>
  <div style="margin-top:var(--s2)" v-if="todos.length"><todo-row-compact v-for="t in todos" :key="t.id" :t="t" :n="n"/></div>
  <div class="acts">
    <button v-if="singleAttachment" type="button" class="btn sm note-card-attachment"
            :aria-label="singleAttachment.label" :title="singleAttachment.label" @click="H.openAttach(singleAttachment.attachment)">
      <ico :n="singleAttachment.icon"/>{{ singleAttachment.action }}
    </button>
    <button v-else-if="attachments.length > 1" type="button" class="btn sm note-card-attachment"
            :aria-label="'查看 ' + attachments.length + ' 个附件'" @click="H.openNoteDetail(n.id)">
      <ico n="clip"/>附件（{{ attachments.length }}）
    </button>
    <button class="btn sm gh exp" v-if="body" @click="H.expand(n.id)"><ico :n="exp?'chevup':'chev'"/>{{ exp?'收起':'展开详情' }}</button>
    <button class="btn sm" v-if="!savedFile && (n.status==='done'||n.status==='raw')" @click="H.reparse(n.id)"><ico n="refresh"/>重新解析</button>
    <button class="btn sm" v-if="n.imagePath" @click="H.reocr(n.id)"><ico n="scan"/>重新识别图片</button>
    <button class="btn sm" v-if="audio" @click="H.revoice(n.id)"><ico n="mic"/>重新识别语音</button>
    <button class="btn sm" v-if="savedFile" @click="H.editNoteDescription(n)"><ico n="note"/>{{ n.description ? '编辑说明' : '添加说明' }}</button>
    <button class="btn sm" v-if="!fileNote || (savedFile && !attachments.length)" @click="H.pickNoteAttachments(n.id)"><ico n="clip"/>添加附件</button>
    <button class="btn sm" @click="H.addTodoSheet(n.id)"><ico n="plus"/>待办</button>
    <button class="btn sm dg" @click="H.delNote(n.id)"><ico n="trash"/>删除</button>
  </div>
</div>`
}
