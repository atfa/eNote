/* 笔记详情页：首页的行只画标题与关键信息，点开后在这里显示完整正文、关键信息、
   图片、附件与待办。它是全屏弹层（pageSheetVue('noteDetail')），返回键先关它。

   NOTE_DETAIL 是 statebox 里的盒子：openNote / openTodo / jump 写 id，本页读 id。
   S 直接读 statebox（不用 H.S），这样详情页的数据源与首页是同一份 reactive 对象。 */
import { Vue } from '../vue.js'
import { S, NOTE_DETAIL } from '../statebox.js'
import { Ico, NoteMeta, NoteHits, NoteFacts, TodoRowCompact } from '../components/leaf.js'
import { attachmentKind } from '../filesflow.js'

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
    const singleAttachment = computed(() => {
      if (attachments.value.length !== 1) return null
      const attachment = attachments.value[0]
      const kind = attachmentKind(attachment)
      const icon = kind === 'image' ? 'eye' : kind === 'audio' ? 'play' : 'clip'
      const action = kind === 'image' ? '查看图片' : kind === 'audio' ? '播放音频' : '打开附件'
      return { attachment, icon, action, label: attachment.name ? action + '：' + attachment.name : action }
    })
    const fileNote = computed(() => !!note.value && ['manual-file', 'share-file'].includes(note.value.source))
    const savedFile = computed(() => fileNote.value && note.value.status !== 'error')
    const audio = computed(() => attachments.value.some(a => a.role === 'original' && attachmentKind(a) === 'audio'))
    const todos = computed(() => (note.value && note.value.todos) || [])
    const body = computed(() => {
      const n = note.value
      if (!n) return ''
      return savedFile.value ? (n.description || '') : (n.content || '(无正文)')
    })
    return { H, note, hits, attachments, singleAttachment, fileNote, savedFile, audio, todos, body }
  },
  template: `
<div class="note-detail" v-if="note">
  <h2>{{ note.title || '未命名笔记' }}</h2>
  <div class="meta"><note-meta :n="note" :hide-status="savedFile"/></div>
  <div class="hits" v-if="hits"><note-hits :n="note"/></div>
  <img class="thumb" v-if="note.imagePath" :src="'/img?id='+note.id">
  <note-facts :n="note"/>
  <div class="body" v-if="body" v-text="body"></div>
  <div class="errbox" v-if="note.error && !savedFile" v-text="note.error"></div>
  <div class="detail-todos" v-if="todos.length"><todo-row-compact v-for="t in todos" :key="t.id" :t="t" :n="note"/></div>
  <div class="acts">
    <button v-if="singleAttachment" type="button" class="btn sm note-card-attachment"
            :aria-label="singleAttachment.label" :title="singleAttachment.label" @click="H.openAttach(singleAttachment.attachment)">
      <ico :n="singleAttachment.icon"/>{{ singleAttachment.action }}
    </button>
    <button v-else-if="attachments.length > 1" type="button" class="btn sm note-card-attachment"
            :aria-label="'查看 ' + attachments.length + ' 个附件'" @click="H.openNoteAttachments(note.id)">
      <ico n="clip"/>附件（{{ attachments.length }}）
    </button>
    <button class="btn sm" v-if="!savedFile && (note.status==='done'||note.status==='raw')" @click="H.reparse(note.id)"><ico n="refresh"/>重新解析</button>
    <button class="btn sm" v-if="note.imagePath" @click="H.reocr(note.id)"><ico n="scan"/>重新识别图片</button>
    <button class="btn sm" v-if="audio" @click="H.revoice(note.id)"><ico n="mic"/>重新识别语音</button>
    <button class="btn sm" v-if="savedFile" @click="H.editNoteDescription(note)"><ico n="note"/>{{ note.description ? '编辑说明' : '添加说明' }}</button>
    <button class="btn sm" v-if="!fileNote || (savedFile && !attachments.length)" @click="H.pickNoteAttachments(note.id)"><ico n="clip"/>添加附件</button>
    <button class="btn sm" @click="H.addTodoSheet(note.id)"><ico n="plus"/>待办</button>
    <button class="btn sm dg" @click="H.delNote(note.id)"><ico n="trash"/>删除</button>
  </div>
</div>
<div class="empty" v-else>这条笔记已删除，或还没有加载完成</div>`
}
