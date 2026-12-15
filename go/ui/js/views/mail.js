/* 邮件页（第一阶段）：收件箱列表。
   数据全部来自本地缓存（服务端同步后的 enote/mail/<acct>/state.json），
   分页也在本地做：滚动到底加载下一页，不会每次都连 IMAP。

   沿用的坑（与其余视图一致）：
   1) 读模块状态一律 computed()：MAILLIST / MAIL 是 reactive 的。
   2) 模板里用原始值 + {{ }}；一个元素里只放一个 {{ }}。
   3) 模板里用 H.xxx 的函数必须在 setup() 返回 H（闸门⑮ 强制）。
   闸门⑮ 每个文件只取第一处 components 注册表当整份文件的名单：
   components: { EmptyState, Ico, MailRow } */
import { Vue } from '../vue.js'
import { EmptyState } from '../components.js'
import { Ico } from '../components/leaf.js'
import { MAIL, MAILLIST, MAILDETAIL, mailEnter } from '../mailflow.js'

const { computed, inject, onMounted } = Vue

/* 一行邮件：未读点 + 发件人 + 主题 + 时间 + 附件标记。
   未读用左侧圆点而不是加粗整行：中文主题加粗后笔画糊在一起，可读性反而下降。 */
export const MailRow = {
  name: 'MailRow',
  components: { Ico },
  props: ['m'],
  setup(props){
    const H = inject('H');
    return {
      H,
      fromText: computed(function(){
        const list = props.m.from || [];
        if (!list.length) return '（未知发件人）';
        const a = list[0];
        if (a.name) return a.name;
        return a.mailbox ? (a.mailbox + (a.host ? '@' + a.host : '')) : '';
      }),
      cls: computed(function(){
        return 'mailrow' + (props.m.seen ? '' : ' unread');
      })
    };
  },
  template: `
  <button type="button" :class="cls" @click="H.mailOpenRow(m.uid)">
    <span class="mdot" aria-hidden="true"></span>
    <span class="mmain">
      <span class="mtop"><span class="mfrom">{{ fromText }}</span><span class="mtime">{{ m.dateText }}</span></span>
      <span class="msubj">{{ m.subject }}</span>
      <span class="mmeta">
        <span class="matt" v-if="m.hasAttach"><ico n="clip" cls="s"/>{{ m.attachCount }}</span>
        <span class="msaved" v-if="m.noteId">已存笔记</span>
      </span>
    </span>
  </button>`
};

export const MailView = {
  name: 'MailView',
  components: { EmptyState, Ico, MailRow },
  setup(){
    const H = inject('H');
    onMounted(mailEnter);
    return {
      H,
      list: MAILLIST,
      cfg: MAIL,
      /* 三态与附件页同序：未配置 → 未同步（骨架/空态）→ 列表。
         未配置时不能画「暂无邮件」，那会让用户以为邮箱是空的。 */
      state: computed(function(){
        if (!MAIL.loaded) return 'loading';
        if (!MAIL.configured) return 'unconfigured';
        if (!MAILLIST.loaded) return 'loading';
        if (!MAILLIST.items.length) return 'empty';
        return 'list';
      }),
      syncLine: computed(function(){
        if (MAILLIST.syncing) return '正在收取…';
        if (MAILLIST.syncedAt) return '上次收取 ' + MAILLIST.syncedAt + ' · 共 ' + MAILLIST.total + ' 封';
        return '';
      }),
      openDetail: computed(function(){ return MAILDETAIL.uid > 0 })
    };
  },
  template: `
<div class="mailbar">
  <button class="btn sm" id="mailRefresh" @click="H.mailSyncNow()" :disabled="list.syncing || !cfg.configured">
    <ico n="refresh" cls="s"/>{{ list.syncing ? '收取中' : '收取' }}
  </button>
  <span class="mailbar-line">{{ syncLine }}</span>
  <button class="btn sm gh" id="mailConfig" @click="H.mailSettingsSheet()">设置</button>
</div>
<div class="errbox" v-if="list.error" id="mailErr">{{ list.error }}</div>
<div class="mailnotice" v-if="list.notice && !list.error" id="mailNotice">{{ list.notice }}</div>

<empty-state v-if="state === 'loading'" icon="mail" title="正在读取邮件" sub="读取本地缓存"/>
<empty-state v-else-if="state === 'unconfigured'" icon="mail" title="还没有配置邮箱"
             sub="填写收件服务器、账号与授权码后即可查看邮件"/>
<empty-state v-else-if="state === 'empty'" icon="inbox" title="收件箱是空的"
             sub="点上方「收取」从服务器拉取"/>
<template v-else>
  <mail-row v-for="m in list.items" :key="m.uid" :m="m"/>
  <div class="acts" v-if="list.hasMore" style="justify-content:center">
    <button class="btn sm" id="mailMore" @click="H.mailLoadMore()" :disabled="list.busy">
      {{ list.busy ? '加载中…' : '加载更多' }}
    </button>
  </div>
</template>`
};

export default MailView;
