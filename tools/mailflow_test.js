// mailflow 的动态门禁：点开一封未读邮件，未读标志必须真的改变。
//
// 真机 bug：点开新邮件，列表上的未读点不动。原因是打开正文只发了 BODY.PEEK 取正文，
// 没有任何一步去写 \Seen —— 静态闸门认不出「少发了一个请求」，这里把 mailflow.js
// 求值出来，断言打开会发 /api/mail/read，并且服务器写入失败时未读点要还原。
//
// 跑法：node --experimental-vm-modules --test tools/mailflow_test.js（test.sh 会调用）
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const js = path.join(__dirname, '../go/ui/js');

async function fixture() {
  const calls = [];
  let apiImpl = async () => ({ ok: true });
  const context = vm.createContext({ window: {}, console });
  const stub = (exports) => new vm.SyntheticModule(Object.keys(exports), function(){
    for (const [name, value] of Object.entries(exports)) this.setExport(name, value);
  }, {context});
  const vue = stub({ Vue: { reactive: (o) => o } });
  const net = stub({ api: (url, body) => { calls.push([url, body]); return apiImpl(url, body); } });
  const app = stub({ refresh(){} });
  const flow = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'mailflow.js'), 'utf8'), {context});
  await flow.link(name => ({
    './vue.js': vue, './netflow.js': net, './app.js': app,
  }[name]));
  await flow.evaluate();
  return {
    ...flow.namespace,
    calls,
    readCalls(){ return calls.filter(([url]) => url === '/api/mail/read') },
    setApi(fn){ apiImpl = fn },
    /* 未 await 的已读请求在下一个微任务队列里跑完：等它落地再断言。 */
    async flush(){ for (let i = 0; i < 8; i++) await Promise.resolve() },
  };
}

test('打开未读邮件后：未读标志清掉，并发出一次标已读请求', async () => {
  const f = await fixture();
  f.MAILLIST.items = [{ uid: 7, seen: false, subject: '新邮件' }];
  await f.mailOpen(7);
  await f.flush();

  assert.equal(f.MAILLIST.items[0].seen, true, '打开邮件后列表项还是未读——未读点不会消失');
  const read = f.readCalls();
  assert.equal(read.length, 1, '打开邮件没有发 /api/mail/read，服务器上的 \\Seen 不会变');
  assert.equal(read[0][1].uid, 7, '标已读请求没带上邮件的 UID');
});

test('已读的邮件不重复连服务器', async () => {
  const f = await fixture();
  f.MAILLIST.items = [{ uid: 8, seen: true, subject: '旧邮件' }];
  await f.mailMarkRead(8);
  await f.flush();
  assert.equal(f.readCalls().length, 0);
});

test('标已读先改本地：请求还在飞的时候未读点已经消失', async () => {
  const f = await fixture();
  f.MAILLIST.items = [{ uid: 9, seen: false }];
  let release;
  f.setApi(() => new Promise(r => { release = () => r({ ok: true }) }));
  const p = f.mailMarkRead(9);
  assert.equal(f.MAILLIST.items[0].seen, true, '本地先行失效：用户要等一次 IMAP 往返才看到未读点消失');
  release();
  await p;
  assert.equal(f.MAILLIST.items[0].seen, true);
});

test('服务器写入成功：回包期间列表被重拉也不会把未读点带回来', async () => {
  const f = await fixture();
  f.MAILLIST.items = [{ uid: 12, seen: false }];
  let release;
  f.setApi(() => new Promise(r => { release = () => r({ ok: true }) }));
  const p = f.mailMarkRead(12);
  // 用户切页再回来，列表从缓存重拉：这一步拿到的还是未读。
  f.MAILLIST.items = [{ uid: 12, seen: false, subject: '重拉的' }];
  release();
  await p;
  assert.equal(f.MAILLIST.items[0].seen, true, '回包后没有重新落已读，未读点会闪回来');
});

test('服务器写入失败：未读点还原并说明原因', async () => {
  const f = await fixture();
  f.MAILLIST.items = [{ uid: 10, seen: false }];
  f.setApi(async () => ({ ok: false, error: '连接 mail.example.com:993 失败' }));
  await f.mailMarkRead(10);

  assert.equal(f.MAILLIST.items[0].seen, false, '服务器没写成功却显示已读，换客户端看到的是两套状态');
  assert.match(f.MAILLIST.notice, /连接 mail\.example\.com:993 失败/,
    '失败要说明原因，否则用户不知道未读点为什么又回来了');
});

test('未打开正文（正文读取失败）不标已读', async () => {
  const f = await fixture();
  f.MAILLIST.items = [{ uid: 11, seen: false }];
  f.setApi(async () => ({ ok: false, error: '服务器没响应' }));
  await f.mailOpen(11);
  await f.flush();
  assert.equal(f.MAILLIST.items[0].seen, false);
  assert.equal(f.readCalls().length, 0, '正文没读到时不该把这个请求发出去');
});
