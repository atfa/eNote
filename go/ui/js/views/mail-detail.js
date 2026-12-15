/* 邮件正文（第二层弹层，与附件预览同构）。
   正文是服务端抽好的纯文本：text/plain 原样，HTML 邮件已转成可读文本（段落、列表、引用、
   「文字（地址）」形式的链接）。这里不做任何 HTML 渲染，因此邮件里的样式与脚本
   到不了 WebView。

   沿用的坑：模板里用原始值 + {{ }}；用 H.xxx 的组件要在 setup() 返回 H（闸门⑮）。
   闸门⑮ 组件名单：
   components: { Ico } */
import { Vue } from '../vue.js'
import { Ico } from '../components/leaf.js'
import { attachmentKind, attachGlyphName } from '../filesflow.js'
import { MAILDETAIL, mailAttachURL } from '../mailflow.js'

const { computed, inject } = Vue

function fromLine(list){
  if (!list || !list.length) return '';
  return list.map(function(a){
    if (a.name && a.mailbox) return a.name + ' <' + a.mailbox + (a.host ? '@' + a.host : '') + '>';
    if (a.mailbox) return a.mailbox + (a.host ? '@' + a.host : '');
    return a.name || '';
  }).join('、');
}

function sizeText(n){
  n = n || 0;
  if (n >= 1048576) return (n / 1048576).toFixed(1) + ' MB';
  if (n >= 1024) return Math.round(n / 1024) + ' KB';
  return n + ' B';
}

export const MailDetailView = {
  name: 'MailDetailView',
  components: { Ico },
  setup(){
    const H = inject('H');
    return {
      H,
      d: MAILDETAIL,
      fromText: computed(function(){ return fromLine(MAILDETAIL.from) }),
      toText: computed(function(){ return fromLine(MAILDETAIL.to) }),
      /* 只有 HTML 邮件才提示「已转成文本」：纯文本邮件没这回事，多一行说明是噪音。 */
      converted: computed(function(){ return MAILDETAIL.bodyKind === 'html-text' }),
      attachments: computed(function(){
        return (MAILDETAIL.attachments || []).map(function(a){
          return { part: a.part, name: a.name, mime: a.mime,
                   sizeText: sizeText(a.size),
                   icon: attachGlyphName({ kind: attachmentKind({ mime: a.mime }) }),                   url: mailAttachURL(MAILDETAIL.uid, a.part) };
        });
      })
    };
  },
  template: `
<div class="mailpage">
<div class="mailscroll">
<div class="mailhead">
  <h2 class="mailtitle" id="mailTitle">{{ d.subject }}</h2>
  <div class="mailfrom" id="mailFrom">{{ fromText }}</div>
  <div class="mailmeta" id="mailMeta">
    <span v-if="d.dateText">{{ d.dateText }}</span>
    <span v-if="toText">收件人 {{ toText }}</span>
  </div>
</div>
<div class="body" v-if="d.loading" id="mailLoading"><span class="spin"></span> 正在读取正文…</div>
<div class="errbox" v-else-if="d.error" id="mailBodyErr">{{ d.error }}</div>
<template v-else>
  <div class="fhint" v-if="converted">这是一封 HTML 邮件，已转成纯文本显示。</div>
  <div class="mailbody" id="mailBody">{{ d.bodyText || '（这封邮件没有正文）' }}</div>
  <template v-if="attachments.length">
    <div class="pgroup">附件 {{ attachments.length }} 个</div>
    <div class="card mailatts">
      <div class="mailatt" v-for="a in attachments" :key="a.part">
        <span class="mailatt-ico"><ico :n="a.icon"/></span>
        <span class="mailatt-info">
          <span class="mailatt-name">{{ a.name }}</span>
          <span class="mailatt-size">{{ a.sizeText }}</span>
        </span>
        <a class="btn sm" :href="a.url" :download="a.name" target="_blank" rel="noopener">下载</a>
      </div>
    </div>
  </template>
  <div :class="'fhint' + (d.downloadOK ? '' : ' dlbad')" v-if="d.downloadLine" id="mailDlLine">{{ d.downloadLine }}</div>
</template>
</div>
<!-- 底部固定操作区：整宽圆角矩形按钮，独立于滚动正文之外，长正文滑到哪儿都能点。 -->
<div class="mailfoot">
  <button v-if="!d.savedNoteId" class="mailcta" id="mailToNote"
          @click="H.mailToNote()" :disabled="d.saving">
    {{ d.saving ? '正在保存…' : '添加到笔记' }}
  </button>
  <button v-else class="mailcta done" id="mailOpenNote" @click="H.mailOpenSavedNote()">
    <ico n="check-circle" cls="s"/>已添加到笔记
  </button>
</div>
</div>`
};

export default MailDetailView;
