/* 笔记详情页：首页的行只画标题与关键信息，点开后在这里显示完整正文、关键信息、
   图片、附件与待办。它是全屏弹层（pageSheetVue('noteDetail')），返回键先关它。

   NOTE_DETAIL 是 statebox 里的盒子：openNote / openTodo / jump 写 id，本页读 id。
   S 直接读 statebox（不用 H.S），这样详情页的数据源与首页是同一份 reactive 对象。 */
import { Vue } from '../vue.js'
import { S, NOTE_DETAIL } from '../statebox.js'
import { toast } from '../netflow.js'
import { Ico, NoteMeta, NoteHits, NoteFacts, TodoRowCompact } from '../components/leaf.js'
import { attachmentKind, attachmentTile } from '../filesflow.js'

const { computed, inject } = Vue

export const NoteDetailView = {
  name: 'NoteDetailView',
  components: { Ico, NoteMeta, NoteHits, NoteFacts, TodoRowCompact },
  setup(){
    const H = inject('H')
    const note = computed(() => (S.notes || []).find(n => n.id === NOTE_DETAIL.id))
    const hits = computed(() => {
      const n = note.value
      const w = n && H.SR.where && H.SR.where[n.id]
      return !!(w && w.length)
    })
    const attachments = computed(() => (note.value && note.value.attachments) || [])
    /* 所有附件（图片缩略图 + 文件类型卡）一次铺开；旧笔记只有 imagePath 时补一张图片卡。
       已迁移的 imagePath 不再重复显示：attachments 里有 original 图片就只认附件。 */
    const tiles = computed(() => {
      const n = note.value
      if (!n) return []
      const out = []
      if (n.imagePath && !attachments.value.some(a => a.role === 'original' && attachmentKind(a) === 'image')) {
        const legacy = attachmentTile({ id: n.id, name: '原始图片', mime: 'image/jpeg', kind: 'image',
          src: '/img?id=' + encodeURIComponent(n.id) })
        legacy.legacy = true
        out.push(legacy)
      }
      attachments.value.forEach(function(a){ out.push(attachmentTile(a)) })
      return out
    })
    const canAddAttachment = computed(() => !!note.value && note.value.status !== 'error')
    const fileNote = computed(() => !!note.value && ['manual-file', 'share-file'].includes(note.value.source))
    const savedFile = computed(() => fileNote.value && note.value.status !== 'error')
    const audio = computed(() => attachments.value.some(a => a.role === 'original' && attachmentKind(a) === 'audio'))
    const todos = computed(() => (note.value && note.value.todos) || [])
    const body = computed(() => {
      const n = note.value
      if (!n) return ''
      return savedFile.value ? (n.description || '') : (n.content || '(无正文)')
    })
    const EMPTY_BODY = '(无正文)'
    const canCopy = computed(() => !!body.value && body.value !== EMPTY_BODY)
    function copyBody(){
      const text = body.value
      if (!text || text === EMPTY_BODY) return
      if (window.Android && Android.clipCopy) {
        Android.clipCopy(text)
        toast('正文已复制')
        return
      }
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(
          function(){ toast('正文已复制') },
          function(){ toast('复制失败') })
        return
      }
      toast('当前环境不支持复制')
    }
    return { H, note, hits, attachments, tiles, canAddAttachment, fileNote, savedFile, audio, todos, body, canCopy, copyBody }
  },
  template: `
<div class="note-detail" v-if="note">
  <h2>{{ note.title || '未命名笔记' }}</h2>
  <div class="meta"><note-meta :n="note" :hide-status="savedFile"/></div>
  <div class="hits" v-if="hits"><note-hits :n="note"/></div>
  <div class="att-grid" v-if="tiles.length || canAddAttachment">
    <div v-for="t in tiles" :key="t.key" class="att-tile" role="button" tabindex="0"
         :class="{'is-image': t.kind === 'image'}" :data-kind="t.kind" :aria-label="t.label"
         @click="H.previewAttachment(t.attachment, note.id)" @keydown.enter="H.previewAttachment(t.attachment, note.id)">
      <img v-if="t.kind === 'image'" class="att-thumb" :src="t.src" :alt="t.name">
      <span v-else class="att-mark"><ico :n="t.icon"/><em v-if="t.letter">{{ t.letter }}</em></span>
      <span class="att-info"><b>{{ t.name }}</b><small>{{ t.typeLabel }} · {{ t.sizeLabel }}</small></span>
      <button v-if="!t.legacy" type="button" class="att-del" :aria-label="'删除附件 ' + t.name"
              :title="'删除附件 ' + t.name" @click.stop="H.delAttach(t.attachment.id, t.name)">
        <ico n="x"/>
      </button>
    </div>
    <button v-if="canAddAttachment" type="button" class="att-tile att-add"
            aria-label="添加附件" @click="H.pickNoteAttachments(note.id)">
      <span class="att-mark"><ico n="plus"/></span>
      <span class="att-info"><b>添加附件</b><small>可多选图片和文件</small></span>
    </button>
  </div>
  <note-facts :n="note"/>
  <div class="body" v-if="body" v-text="body"></div>
  <div class="errbox" v-if="note.error && !savedFile" v-text="note.error"></div>
  <div class="detail-todos" v-if="todos.length"><todo-row-compact v-for="t in todos" :key="t.id" :t="t" :n="note"/></div>
  <div class="acts">
    <button class="btn sm" v-if="!savedFile && (note.status==='done'||note.status==='raw')" @click="H.reparse(note.id)"><ico n="refresh"/>重新解析</button>
    <button class="btn sm" v-if="note.imagePath" @click="H.reocr(note.id)"><ico n="scan"/>重新识别图片</button>
    <button class="btn sm" v-if="audio" @click="H.revoice(note.id)"><ico n="mic"/>重新识别语音</button>
    <button class="btn sm" v-if="savedFile" @click="H.editNoteDescription(note)"><ico n="note"/>{{ note.description ? '编辑说明' : '添加说明' }}</button>
    <button class="btn sm" @click="H.addTodoSheet(note.id)"><ico n="plus"/>待办</button>
    <button class="btn sm dg" @click="H.delNote(note.id)"><ico n="trash"/>删除</button>
    <button class="btn sm" v-if="canCopy" @click="copyBody"><ico n="clipboard"/>复制正文</button>
  </div>
</div>
<div class="empty" v-else>这条笔记已删除，或还没有加载完成</div>`
}
