// 两步左滑删除的动态门禁：滑开量、两步确认、滑开时行内点击只收回、同一时间只有一行滑开。
//
// 静态闸门只能看模板里绑了哪些 handler；「滑到一半回弹、滑过阈值停在 88、第一次点只换文案、
// 第二次点才真删、滑开时点勾选框不勾」都是行为，只有真喂一遍触摸序列才知道。
// 这里把 js/swipe.js 在 vm 里求值出来（与 tools/preview_swipe_test.js 同一套桩），直接断言。
//
// 跑法：node --experimental-vm-modules --test tools/swipe_test.js
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const js = path.join(__dirname, '../go/ui/js');

function stub(exports, context) {
  return new vm.SyntheticModule(Object.keys(exports), function(){
    for (const [name, value] of Object.entries(exports)) this.setExport(name, value);
  }, { context });
}

async function swipeRow() {
  // reactive / ref / computed 的最小实现：state 的属性直接读写，computed 每次求值。
  const Vue = {
    reactive: (x) => x,
    ref: (v) => ({ value: v }),
    computed: (fn) => ({ get value(){ return fn() } }),
  };
  const context = vm.createContext({ console, Math });
  const vue = stub({ Vue }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'swipe.js'), 'utf8'), { context });
  await mod.link(name => ({ './vue.js': vue }[name]));
  await mod.evaluate();
  const { useSwipeRow } = mod.namespace;
  const deleted = [], tapped = [];
  const key = 'n1|t1';
  const row = useSwipeRow(() => key, () => tapped.push(key), () => deleted.push(key));
  const touch = (x, y) => ({ touches: [{ clientX: x, clientY: y }], cancelable: true, preventDefault(){} });
  return {
    row, deleted, tapped, key,
    down(x, y){ row.down(touch(x, y)) },
    move(x, y){ row.move(touch(x, y)) },
    up(){ row.up() },
    offset(){ return row.offset.value },
    swiped(){ return row.swiped.value },
    confirm(){ return row.confirm.value },
  };
}

test('左滑超过阈值停在 88，并进入滑开态', async () => {
  const s = await swipeRow();
  s.down(300, 200); s.move(150, 200); s.up();
  assert.equal(s.offset(), -88);
  assert.equal(s.swiped(), true);
  assert.equal(s.confirm(), false);
});

test('左滑不足 40 回弹到 0，不进入滑开态', async () => {
  const s = await swipeRow();
  s.down(300, 200); s.move(280, 200); s.up();
  assert.equal(s.offset(), 0);
  assert.equal(s.swiped(), false);
});

test('竖向为主的拖动不算左滑，位移保持 0', async () => {
  const s = await swipeRow();
  s.down(300, 200); s.move(280, 400); s.up();
  assert.equal(s.offset(), 0);
  assert.equal(s.swiped(), false);
});

test('第一次点删除只换成确认态，第二次点才真删', async () => {
  const s = await swipeRow();
  s.row.askDelete();
  assert.equal(s.confirm(), true);
  assert.equal(s.offset(), -88);
  assert.deepEqual(s.deleted, []);
  s.row.askDelete();
  assert.deepEqual(s.deleted, [s.key]);
  assert.equal(s.confirm(), false);
  assert.equal(s.offset(), 0);
});

test('滑开时点行内子控件只收回行，不触发子控件动作', async () => {
  const s = await swipeRow();
  s.row.askDelete();
  let child = 0;
  // 子控件的 click 先跑：capture 阶段拦下并 stopPropagation，子控件自己的 handler 没机会跑。
  const e = { stopPropagation(){ child = -1 }, preventDefault(){} };
  s.row.tapCapture(e);
  assert.equal(child, -1);
  assert.equal(s.offset(), 0);
  assert.deepEqual(s.deleted, []);
});

test('未滑开时点整行走 onTap，滑开时只收回', async () => {
  const s = await swipeRow();
  s.row.tap({});
  assert.deepEqual(s.tapped, [s.key]);
  s.row.askDelete();
  s.row.tap({});
  assert.deepEqual(s.tapped, [s.key]);
  assert.equal(s.offset(), 0);
});

test('同一时间只有一行滑开：滑第二行时第一行归零', async () => {
  const Vue = { reactive: (x) => x, ref: (v) => ({ value: v }), computed: (fn) => ({ get value(){ return fn() } }) };
  const context = vm.createContext({ console, Math });
  const vue = stub({ Vue }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'swipe.js'), 'utf8'), { context });
  await mod.link(name => ({ './vue.js': vue }[name]));
  await mod.evaluate();
  const { useSwipeRow } = mod.namespace;
  const a = useSwipeRow(() => 'a', null, () => {});
  const b = useSwipeRow(() => 'b', null, () => {});
  const touch = (x, y) => ({ touches: [{ clientX: x, clientY: y }], cancelable: true, preventDefault(){} });
  a.down(touch(300, 200)); a.move(touch(150, 200)); a.up();
  assert.equal(a.offset.value, -88);
  b.down(touch(300, 200)); b.move(touch(150, 200)); b.up();
  assert.equal(b.offset.value, -88);
  assert.equal(a.offset.value, 0);
});

test('已滑开的行再左滑一次就真删（用户要的「滑一次、再滑一次」）', async () => {
  const s = await swipeRow();
  s.down(300, 200); s.move(150, 200); s.up();
  assert.equal(s.offset(), -88);
  assert.deepEqual(s.deleted, []);
  s.down(300, 200); s.move(260, 200); s.up();
  assert.deepEqual(s.deleted, [s.key]);
  assert.equal(s.offset(), 0);
});

test('已滑开的行再左滑但距离不够（<24）不删，只是保持滑开', async () => {
  const s = await swipeRow();
  s.down(300, 200); s.move(150, 200); s.up();
  s.down(300, 200); s.move(290, 200); s.up();
  assert.deepEqual(s.deleted, []);
  assert.equal(s.offset(), -88);
});

test('已滑开的行再右滑不删，收回成关闭态（右滑是取消手势）', async () => {
  const s = await swipeRow();
  s.down(300, 200); s.move(150, 200); s.up();
  s.down(150, 200); s.move(230, 200); s.up();
  assert.deepEqual(s.deleted, []);
  assert.equal(s.offset(), 0);
});
