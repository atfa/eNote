// 整理页默认勾选的动态门禁：剪贴板页与截图页开页只勾最近一条。
//
// 静态闸门㉙ 只能看出「load 里写了 newest 游标」，看不出行为：列表顺序、已存在勾选的
// 沿用、条目为空这几种输入下算出来的 sel 是什么，只有真跑一遍 loadClips / loadShots 才知道。
// 这里把两个模块在 vm 里求值出来（与 tools/noteflow_test.js 同一套桩），直接断言 sel。
//
// 跑法：node --experimental-vm-modules --test tools/selection_test.js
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

async function fixture(file, apiPath, payload) {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  let response = payload;
  const vue = stub({ Vue: { reactive: (x) => x } }, context);
  const app = stub({
    S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){}, relTime(){ return '刚刚' }
  }, context);
  const net = stub({ api: async () => response, toast(){} }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: { value: null } }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, file), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  return {
    ns: mod.namespace,
    setPayload(next){ response = next },
    apiPath
  };
}

test('剪贴板页：开页只勾最近一条（列表第 0 条），其余不勾', async () => {
  const f = await fixture('clipflow.js');
  f.setPayload({ clips: [{ id: 'a' }, { id: 'b' }, { id: 'c' }] });
  await f.ns.loadClips();
  assert.deepEqual({ ...f.ns.CLIP.sel }, { a: true, b: false, c: false });
});

test('剪贴板页：用户改过的勾选在重载后沿用，没改过的保持不勾', async () => {
  const f = await fixture('clipflow.js');
  f.setPayload({ clips: [{ id: 'a' }, { id: 'b' }] });
  await f.ns.loadClips();
  f.ns.clipPick('b');
  await f.ns.loadClips();
  assert.deepEqual({ ...f.ns.CLIP.sel }, { a: true, b: true });
});

test('剪贴板页：列表为空时勾选集合为空', async () => {
  const f = await fixture('clipflow.js');
  f.setPayload({ clips: [] });
  await f.ns.loadClips();
  assert.deepEqual({ ...f.ns.CLIP.sel }, {});
});

test('剪贴板页：页开着时来了新内容，自动勾选让位给新的一条（不会两条同时勾着）', async () => {
  const f = await fixture('clipflow.js');
  f.setPayload({ clips: [{ id: 'a' }, { id: 'b' }] });
  await f.ns.loadClips();
  assert.deepEqual({ ...f.ns.CLIP.sel }, { a: true, b: false });
  f.setPayload({ clips: [{ id: 'n' }, { id: 'a' }, { id: 'b' }] });
  await f.ns.loadClips();
  assert.deepEqual({ ...f.ns.CLIP.sel }, { n: true, a: false, b: false });
});

test('剪贴板页：用户手动勾过那条就不让位（新内容来时两条都勾着是用户的意思）', async () => {
  const f = await fixture('clipflow.js');
  f.setPayload({ clips: [{ id: 'a' }, { id: 'b' }] });
  await f.ns.loadClips();
  f.ns.clipPick('a');          // 用户把默认那条取消
  f.ns.clipPick('a');          // 再勾回来：现在是用户的意思，不再是自动勾的
  f.setPayload({ clips: [{ id: 'n' }, { id: 'a' }, { id: 'b' }] });
  await f.ns.loadClips();
  assert.deepEqual({ ...f.ns.CLIP.sel }, { n: true, a: true, b: false });
});

test('截图页：页开着时来了新截图，自动勾选让位给新的最新一张', async () => {
  const f = await fixture('shotflow.js');
  f.setPayload({ shots: [{ id: 'x' }, { id: 'y' }] });
  await f.ns.loadShots();
  assert.deepEqual({ ...f.ns.SHOTS.sel }, { x: true, y: false });
  f.setPayload({ shots: [{ id: 'n' }, { id: 'x' }, { id: 'y' }] });
  await f.ns.loadShots();
  assert.deepEqual({ ...f.ns.SHOTS.sel }, { n: true, x: false, y: false });
});

test('截图页：开页只勾最新一张，其余不勾', async () => {
  const f = await fixture('shotflow.js');
  f.setPayload({ shots: [{ id: 'x' }, { id: 'y' }, { id: 'z' }] });
  await f.ns.loadShots();
  assert.deepEqual({ ...f.ns.SHOTS.sel }, { x: true, y: false, z: false });
});

test('截图页：用户取消默认那张之后，重载不会把它勾回来', async () => {
  const f = await fixture('shotflow.js');
  f.setPayload({ shots: [{ id: 'x' }, { id: 'y' }] });
  await f.ns.loadShots();
  f.ns.shotPick('x');
  await f.ns.loadShots();
  assert.deepEqual({ ...f.ns.SHOTS.sel }, { x: false, y: false });
});
