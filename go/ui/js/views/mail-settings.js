/* 设置 · 邮件（第一阶段：单账号 IMAP 收件配置）。
   这一页只做「把服务器、账号、授权码填进去并验证连通」。邮件列表、正文与附件在
   邮件页（views/mail.js），账号凭据存在独立的 enote/mail/account.json，
   不进 settings.json —— 后者会被导出备份带走。

   沿用的坑（与其余设置页一致）：
   1) 读模块状态一律 computed()：MAIL 是 reactive 的，整包赋值后裸读会失效。
   2) 输入框单向 :value.attr + @input 回写 MAIL，不重建 DOM（重建会打断输入法组合中状态）。
   3) 模板里用 H.xxx 的函数必须在 setup() 返回 H（闸门⑮ 强制）；本页没有 H.xxx 调用，
      四个动作直接从 mailflow 引入，模板里写裸名。
   闸门⑮ 组件名单：
   components: {} */
import { Vue } from '../vue.js'
import { MAIL, SECURITY_LABELS, mailConfigLoad, mailSetSecurity, mailConfigSave, mailTest, mailLogout } from '../mailflow.js'

const { computed, inject, onMounted } = Vue

export const MailSettingsView = {
  name: 'MailSettingsView',
  setup(){
    const H = inject('H');
    onMounted(mailConfigLoad);
    return {
      H,
      m: MAIL,
      securityLabels: SECURITY_LABELS,
      mailSetSecurity, mailConfigSave, mailTest, mailLogout,
      /* 已配置时把「上次验证」摆出来：用户换授权码后能立刻看出这一栏有没有刷新。 */
      statusLine: computed(function(){
        if (MAIL.error) return MAIL.error;
        if (!MAIL.configured) return '尚未配置';
        return MAIL.checkedAt ? ('上次验证：' + MAIL.checkedAt) : '已保存，尚未验证';
      }),
      statusCls: computed(function(){
        return 'body' + (MAIL.configured && !MAIL.error ? '' : ' dim');
      }),
      secretHint: computed(function(){
        return MAIL.hasSecret ? '已保存授权码，留空表示不修改' : '邮箱的 IMAP 授权码，不是登录密码';
      })
    };
  },
  template: `
<div class="pgroup">收件服务器</div>
<div class="card">
  <label>服务器地址</label>
  <input id="mailHost" :value.attr="m.host" @input="m.host = $event.target.value"
         placeholder="imap.example.com" autocomplete="off" spellcheck="false">
  <div class="grid2">
    <div>
      <label>端口</label>
      <input id="mailPort" :value.attr="m.port" inputmode="numeric"
             @input="m.port = $event.target.value" placeholder="993">
    </div>
    <div>
      <label>加密方式</label>
      <select id="mailSecurity" :value="m.security" @change="mailSetSecurity($event.target.value)">
        <option v-for="s in securityLabels" :key="s.v" :value="s.v">{{ s.text }}</option>
      </select>
    </div>
  </div>
  <div class="fhint">主流服务商：TLS 与 993 端口。老服务商可能要求 STARTTLS 与 143。</div>
</div>
<div class="pgroup">账号</div>
<div class="card">
  <label>邮箱账号</label>
  <input id="mailUser" :value.attr="m.username" @input="m.username = $event.target.value"
         placeholder="name@example.com" autocomplete="off" spellcheck="false">
  <label>授权码</label>
  <input id="mailSecret" type="password" :value.attr="m.secret"
         @input="m.secret = $event.target.value" :placeholder="secretHint" autocomplete="off">
  <div class="fhint">QQ、163、Gmail 等需要先在网页版开启 IMAP 并生成授权码；这里填授权码，不填登录密码。</div>
  <label>发件人显示名（可选）</label>
  <input id="mailFrom" :value.attr="m.fromName" @input="m.fromName = $event.target.value"
         placeholder="留空则用账号本身">
</div>
<div class="pgroup">连接</div>
<div class="card">
  <div :class="statusCls" id="mailStatus" role="status">{{ statusLine }}</div>
  <div class="body" v-if="m.testLine" id="mailTestLine">{{ m.testLine }}</div>
  <div class="body" v-if="m.testBody" id="mailTestBody">{{ m.testBody }}</div>
  <div class="acts">
    <button class="btn pri" id="mailSave" @click="mailConfigSave()" :disabled="m.busy">保存</button>
    <button class="btn" id="mailTest" @click="mailTest()" :disabled="m.busy">{{ m.busy ? '连接中…' : '测试连接' }}</button>
    <button class="btn dg" id="mailLogout" v-if="m.configured" @click="mailLogout()" :disabled="m.busy">清除账号</button>
  </div>
  <div class="fhint">测试连接只做登录与只读打开收件箱，不会改变服务器上任何邮件的已读状态。</div>
</div>`
};

export default MailSettingsView;
