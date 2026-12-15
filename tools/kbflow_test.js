// kbflow 的动态门禁：知识库搜索的旧请求不能覆盖新结果，清空后必须回到资料列表。
//
// 真机 bug：搜索「风险」没有结果，清空后再搜仍显示上次结果；原因是清空只改了
// KB.q，没有让飞行中的请求失效。这里把 kbflow.js 在 vm 里求值，直接断言序号。
//
// 跑法：node --experimental-vm-modules --test tools/kbflow_test.js
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const js = path.join(__dirname, '../go/ui/js');

async function fixture() {
  const calls = [];
  let apiImpl = async () => ({ ok: true, items: [] });
  const context = vm.createContext({ setTimeout, clearTimeout, console });
  const stub = (exports) => new vm.SyntheticModule(Object.keys(exports), function(){
    for (const [name, value] of Object.entries(exports)) this.setExport(name, value);
  }, {context});
  const vue = stub({ Vue: { reactive: (o) => o } });
  const net = stub({ api: (url) => { calls.push(url); return apiImpl(url); } });
  const load = (file) => new vm.SourceTextModule(fs.readFileSync(path.join(js, file), 'utf8'), {context});
  const flow = load('kbflow.js');
  await flow.link(name => ({ './vue.js': vue, './netflow.js': net }[name]));
  await flow.evaluate();
  const KB = flow.namespace.KB;
  return {
    KB, calls,
    now: flow.namespace.kbQueryNow,
    input: flow.namespace.kbQueryInput,
    setApi(fn){ apiImpl = fn },
  };
}

function deferred() {
  let resolve, reject;
  const promise = new Promise((res, rej) => { resolve = res; reject = rej });
  return { promise, resolve, reject };
}

test('清空搜索：飞行中的旧请求回来后不得覆盖空结果', async () => {
  const f = await fixture();
  const slow = deferred();
  f.setApi(() => slow.promise);
  f.KB.q = '风险';
  f.now();
  f.KB.q = '';
  f.now();
  assert.equal(f.KB.results.length, 0);
  assert.equal(f.KB.searching, false);
  slow.resolve({ ok: true, items: [{ key: 'note:old', title: '旧结果' }] });
  await new Promise(r => setTimeout(r, 0));
  assert.equal(f.KB.results.length, 0, '旧请求覆盖了清空后的结果');
  assert.equal(f.KB.searching, false, '清空后 searching 应复位');
});

test('连续输入：先发的请求后回来也不能覆盖后发的结果', async () => {
  const f = await fixture();
  const first = deferred();
  const second = deferred();
  let n = 0;
  f.setApi(() => { n += 1; return n === 1 ? first.promise : second.promise });
  f.KB.q = '风险';
  f.now();
  f.KB.q = '材料';
  f.input();
  // 越过 280ms 防抖，发第二个请求
  await new Promise(r => setTimeout(r, 320));
  second.resolve({ ok: true, items: [{ key: 'note:new', title: '新结果' }] });
  await new Promise(r => setTimeout(r, 0));
  first.resolve({ ok: true, items: [{ key: 'note:old', title: '旧结果' }] });
  await new Promise(r => setTimeout(r, 0));
  assert.equal(f.KB.results.length, 1);
  assert.equal(f.KB.results[0].key, 'note:new');
  assert.equal(f.KB.searching, false);
});
