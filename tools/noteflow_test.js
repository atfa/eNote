// noteflow 的动态门禁：「重新解析」按钮的防连点闩必须能复位。
//
// 真机 bug：解析失败的笔记点「重新解析」有反应，再点就没了——reparse 把 busy[id]
// 置 1 之后从不复位，闩落下永远开不了。静态闸门认不出这种「少写一行」的错，
// 这里把 noteflow.js 在 vm 里求值出来，直接连点两次断言两次都发了请求。
//
// 跑法：node --experimental-vm-modules --test tools/noteflow_test.js（test.sh 会调用）
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const js = path.join(__dirname, '../go/ui/js');

async function fixture() {
  const calls = [];
  const timers = [];
  let apiImpl = async () => ({ ok: true });
  const S = { settings: {} };
  const busy = {};   // 与桩模块共享同一个对象：测试要直接看闩的状态
  const context = vm.createContext({ setTimeout(fn){ timers.push(fn) }, console });
  const stub = (exports) => new vm.SyntheticModule(Object.keys(exports), function(){
    for (const [name, value] of Object.entries(exports)) this.setExport(name, value);
  }, {context});
  const app = stub({ S, open(){}, expAnim(){}, busy, refresh(){}, render(){},
    askDel(){}, pageSheetVue(){ return Promise.resolve() }, closeSheet(){} });
  const statebox = stub({ NOTE_DETAIL: { id: '' } });
  // 记录与行为分开：setApi 只换行为，calls 永远在——不然「飞行中不重发」这类
  // 用例一换 api 就把计数器也换了，断言 0 !== 1 莫名其妙。
  const net = stub({ api: (url, body) => { calls.push([url, body]); return apiImpl(url, body); }, toast(){} });
  const settings = stub({ saveSettings: async () => ({ ok: true }) });
  const load = (file) => new vm.SourceTextModule(fs.readFileSync(path.join(js, file), 'utf8'), {context});
  const flow = load('noteflow.js');
  await flow.link(name => ({
    './app.js': app, './statebox.js': statebox,
    './netflow.js': net, './settingsflow.js': settings,
  }[name]));
  await flow.evaluate();
  return {
    reparse: flow.namespace.reparse, busy, calls, timers,
    setApi(fn){ apiImpl = fn },
    flush(){ const t = timers.slice(); timers.length = 0; for (const fn of t) fn(); },
  };
}

test('reparse 连点两次：两次都要真的发请求（防连点闩必须复位）', async () => {
  const f = await fixture();
  await f.reparse('n1');
  await f.reparse('n1');
  assert.equal(f.calls.length, 2, '第二次点击被 busy 闩吞了——noteflow 的 reparse 没有复位 busy[id]');
  assert.equal(f.busy.n1, 0);
  f.flush();   // 排队的 refresh 不能炸
});

test('请求期间再点不重复发（闩在飞行中确实生效）', async () => {
  const f = await fixture();
  let release;
  f.setApi(() => new Promise(r => { release = () => r({ ok: true }); }));
  const p = f.reparse('n2');
  await f.reparse('n2');           // 还在飞行中：应被吞掉
  assert.equal(f.calls.length, 1);
  release();
  await p;
  f.setApi(async () => ({ ok: true }));   // 不恢复的话第三次点击又碰到那个永不 resolve 的桩
  await f.reparse('n2');           // 完成后：又能点了
  assert.equal(f.calls.length, 2);
});

test('api 抛错也要复位（一次网络抖动不能把按钮永久废掉）', async () => {
  const f = await fixture();
  f.setApi(async () => { throw new Error('boom'); });
  await f.reparse('n3').catch(() => {});
  assert.equal(f.busy.n3, 0);
  f.setApi(async () => ({ ok: true }));
  await f.reparse('n3');
  // 计数器把抛错那次也算上了（net 桩先记后跑），所以这里期待 2 不是 1。
  assert.equal(f.calls.length, 2);
});
