// 截图预览层的手势与三按钮门禁：左右滑动翻页、底部三个按钮的语义。
//
// 静态闸门只能看模板里写了什么；「往左滑给出 +1、往右滑给出 -1、位移太小或太竖都不算」
// 是行为，只有真跑一遍 setup 才知道。这里把 image-zoom.js 在 vm 里求值，直接喂
// pointer 事件序列（不挂 DOM），并读 shotflow.js 的翻页落点。
//
// 跑法：node --experimental-vm-modules --test tools/preview_swipe_test.js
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

async function zoom() {
  const context = vm.createContext({ console, Promise, Math });
  const vue = stub({ Vue: { ref: () => ({ value: null }), nextTick: (f) => f && f(), watch: () => {} } }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'components/image-zoom.js'), 'utf8'), { context });
  await mod.link(name => ({ '../vue.js': vue }[name]));
  await mod.evaluate();
  const events = [];
  const ctx = mod.namespace.ImageZoom.setup({ src: 'a', alt: '' }, { emit: (n, v) => events.push([n, v]) });
  return {
    events,
    down(x, y, id = 1){ ctx.onDown({ pointerId: id, clientX: x, clientY: y }) },
    move(x, y, id = 1){ ctx.onMove({ pointerId: id, clientX: x, clientY: y }) },
    up(x, y, id = 1){ ctx.onUp({ pointerId: id, clientX: x, clientY: y }) },
    cancel(x, y, id = 1){ ctx.onCancel({ pointerId: id, clientX: x, clientY: y }) }
  };
}

test('往左滑给出 +1（看下一张 = 更旧的一张）', async () => {
  const z = await zoom();
  z.down(300, 200); z.up(120, 205);
  assert.deepEqual(z.events, [['swipe', 1]]);
});

test('往右滑给出 -1（看上一张 = 更新的一张）', async () => {
  const z = await zoom();
  z.down(120, 200); z.up(300, 205);
  assert.deepEqual(z.events, [['swipe', -1]]);
});

test('位移小于阈值不翻页，但要报 0 让轨道回弹（否则图停在半截）', async () => {
  const z = await zoom();
  z.down(300, 200); z.up(280, 202);
  assert.deepEqual(z.events, [['swipe', 0]]);
});

test('竖向为主的拖动不翻页，同样报 0 回弹', async () => {
  const z = await zoom();
  z.down(300, 200); z.up(150, 400);
  assert.deepEqual(z.events, [['swipe', 0]]);
});

test('双指一介入就作废翻页（捏合不是翻页），轨道同时复位', async () => {
  const z = await zoom();
  z.down(300, 200, 1);
  z.move(200, 200, 1);
  z.down(320, 210, 2);
  z.up(300, 200, 2);
  z.up(120, 205, 1);
  // 单指阶段已经发过一次真实位移（拖动了轨道），双指介入时必须把轨道拉回 0；
  // 之后整体不能出现 swipe（捏合不是翻页）。
  assert.deepEqual(z.events, [['drag', -100], ['drag', 0]]);
});

test('pointercancel 不产生翻页，但要报 0 回弹', async () => {
  const z = await zoom();
  z.down(300, 200); z.cancel(120, 205);
  assert.deepEqual(z.events, [['swipe', 0]]);
});

test('翻页落点按列表位置走，到头给提示而不越界', async () => {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  const vue = stub({ Vue: { reactive: (x) => x, shallowRef: (x) => ({ value: x }) } }, context);
  const toasts = [];
  const preview = { value: null };
  const app = stub({ S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){} }, context);
  const net = stub({ api: async () => ({ ok: true }), toast: (m) => toasts.push(m) }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: preview }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'shotflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  const ns = mod.namespace;
  ns.SHOTS.list = [{ id: 'a' }, { id: 'b' }, { id: 'c' }];
  preview.value = { kind: 'image', id: 'b', shot: true, src: '/shotimg?id=b' };
  ns.shotPreviewNav(1);
  assert.equal(preview.value.id, 'c', '往左滑应前进到更旧的一张');
  ns.shotPreviewNav(1);
  assert.equal(preview.value.id, 'c', '最后一张再往前不应越界');
  assert.ok(toasts.includes('已经是最后一张'), '到底了要给提示，否则像手势没识别');
  ns.shotPreviewNav(-1);
  assert.equal(preview.value.id, 'b', '往右滑应退回更新的一张');
  ns.shotPreviewNav(-1);
  assert.equal(preview.value.id, 'a');
  ns.shotPreviewNav(-1);
  assert.equal(preview.value.id, 'a', '第一张再往后不应越界');
  assert.ok(toasts.includes('已经是第一张'));
});

test('选择是双向切换：已选中的那张再点一次就取消', async () => {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  const vue = stub({ Vue: { reactive: (x) => x, shallowRef: (x) => ({ value: x }) } }, context);
  const preview = { value: null };
  const app = stub({ S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){} }, context);
  const net = stub({ api: async () => ({ ok: true }), toast(){} }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: preview }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'shotflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  const ns = mod.namespace;
  ns.SHOTS.list = [{ id: 'a' }, { id: 'b' }];
  preview.value = { kind: 'image', id: 'b', shot: true, src: '/shotimg?id=b',
    prevSrc: '/shotimg?id=a', nextSrc: '' };
  ns.shotPreviewPick(true);
  assert.equal(ns.SHOTS.sel.b, true);
  ns.shotPreviewPick(!ns.SHOTS.sel.b);
  assert.equal(ns.SHOTS.sel.b, false, '已经选中的那张再点一下要取消掉');
});

test('选择 / 不选直接改暂存勾选，且不让位逻辑吞掉用户的动作', async () => {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  const vue = stub({ Vue: { reactive: (x) => x, shallowRef: (x) => ({ value: x }) } }, context);
  const preview = { value: null };
  const app = stub({ S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){} }, context);
  const net = stub({ api: async () => ({ ok: true }), toast(){} }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: preview }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'shotflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  const ns = mod.namespace;
  ns.SHOTS.list = [{ id: 'a' }, { id: 'b' }];
  preview.value = { kind: 'image', id: 'b', shot: true, src: '/shotimg?id=b' };
  ns.shotPreviewPick(true);
  assert.equal(ns.SHOTS.sel.b, true, '「选择」要把这一张勾上');
  assert.equal(ns.SHOTS.picked.b, true, '「选择」是用户动作，必须标记，否则会被让位吞掉');
  ns.shotPreviewPick(false);
  assert.equal(ns.SHOTS.sel.b, false, '「不选」要把这一张取消');
  assert.equal(ns.SHOTS.picked.b, true);
});

test('拖动过程中报真实位移（轨道跟着手指走，不是松手才动）', async () => {
  const z = await zoom();
  z.down(300, 200);
  z.move(260, 202);
  z.move(200, 204);
  z.up(150, 205);
  assert.deepEqual(z.events, [['drag', -40], ['drag', -100], ['swipe', 1]]);
});

test('翻页器：拖到一半松手回弹，越过阈值才翻页', async () => {
  const context = vm.createContext({ console, Promise, Math, nextTick: (f) => f && f() });
  const vue = stub({ Vue: { ref: () => ({ value: null }), nextTick: (f) => f && f(),
    onBeforeUnmount: () => {} } }, context);
  const zoomMod = stub({ ImageZoom: { name: 'ImageZoom' } }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'components/image-pager.js'), 'utf8'), { context });
  await mod.link(name => ({ '../vue.js': vue, './image-zoom.js': zoomMod }[name]));
  await mod.evaluate();
  const P = mod.namespace.ImagePager;
  const navs = [];
  const ctx = P.setup({ src: 'b', alt: '', prevSrc: 'a', nextSrc: 'c' }, { emit: (n, v) => navs.push([n, v]) });
  // 轨道元素用最小假件：只记 style 与 clientWidth
  const el = { clientWidth: 400, style: {} };
  ctx.track.value = el;
  ctx.onDrag(-30);
  assert.equal(el.style.transform, 'translate3d(-30px,0,0)', '拖动时应按位移平移轨道');
  ctx.onSwipe(0);
  assert.equal(el.style.transform, 'translate3d(0px,0,0)', '没越过阈值要回弹到 0');
  ctx.onDrag(-200);
  ctx.onSwipe(1);
  assert.equal(el.style.transform, 'translate3d(-400px,0,0)', '越过阈值应把整条轨道推出一个视口宽');
  ctx.onTransitionEnd();
  assert.deepEqual(navs, [['nav', 1]], '动画走完才通知父组件换图');
  assert.equal(el.style.transform, 'translate3d(0px,0,0)', '换图前轨道瞬移回 0，避免旧图闪一帧');
});

test('翻页器：到头那一侧拖动带阻尼，松手必然回弹', async () => {
  const context = vm.createContext({ console, Promise, Math, nextTick: (f) => f && f() });
  const vue = stub({ Vue: { ref: () => ({ value: null }), nextTick: (f) => f && f(),
    onBeforeUnmount: () => {} } }, context);
  const zoomMod = stub({ ImageZoom: { name: 'ImageZoom' } }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'components/image-pager.js'), 'utf8'), { context });
  await mod.link(name => ({ '../vue.js': vue, './image-zoom.js': zoomMod }[name]));
  await mod.evaluate();
  const ctx = mod.namespace.ImagePager.setup({ src: 'a', alt: '', prevSrc: '', nextSrc: '' },
    { emit(){} });
  const el = { clientWidth: 400, style: {} };
  ctx.track.value = el;
  ctx.onDrag(-100);
  assert.equal(el.style.transform, 'translate3d(-30px,0,0)', '没有下一张时位移应带 0.3 阻尼');
  ctx.onDrag(100);
  assert.equal(el.style.transform, 'translate3d(30px,0,0)', '没有上一张时同样阻尼');
});

test('删除当前这张：调 /api/shots/remove，预览停到邻居；删光则关闭预览层', async () => {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  const vue = stub({ Vue: { reactive: (x) => x, shallowRef: (x) => ({ value: x }) } }, context);
  const preview = { value: null };
  const calls = [];
  let closed = 0;
  const app = stub({ S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){} }, context);
  let stored = [{ id: 'a' }, { id: 'b' }, { id: 'c' }];
  const net = stub({
    api: async (url, body) => {
      calls.push([url, body]);
      if(url === '/api/shots/list') return { ok: true, shots: stored.slice() };
      if(url === '/api/shots/remove'){
        const gone = new Set(body.ids);
        stored = stored.filter(x => !gone.has(x.id));
        return { ok: true };
      }
      return { ok: true };
    },
    toast(){} }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){ closed++ }, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: preview }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'shotflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  const ns = mod.namespace;
  ns.SHOTS.list = stored.slice();
  preview.value = { kind: 'image', id: 'b', shot: true, src: '/shotimg?id=b' };
  await ns.shotPreviewDelete();   // 第一下：进入待确认
  await ns.shotPreviewDelete();   // 第二下：真删
  assert.equal(calls[0][0], '/api/shots/remove', '删除要走服务端，不能只改内存');
  assert.equal(JSON.stringify(calls[0][1]), '{"ids":["b"]}', '删的应该是当前这张');
  assert.equal(preview.value.id, 'c', '删完应停到原位置的邻居');
  assert.equal(ns.SHOTS.sel.b, undefined, '删掉的那条要退出勾选集合');
  // 删到只剩一张再删：预览层关闭
  stored = [{ id: 'z' }];
  ns.SHOTS.list = stored.slice();
  preview.value = { kind: 'image', id: 'z', shot: true, src: '/shotimg?id=z' };
  await ns.shotPreviewDelete();
  await ns.shotPreviewDelete();
  assert.equal(closed, 1, '删光之后预览层要关掉');
});

test('删除是两步：第一下只进入待确认，第二下才真删', async () => {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  const vue = stub({ Vue: { reactive: (x) => x, shallowRef: (x) => ({ value: x }) } }, context);
  const preview = { value: null };
  const calls = [];
  let stored = [{ id: 'a' }, { id: 'b' }];
  const app = stub({ S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){} }, context);
  const net = stub({
    api: async (url, body) => {
      calls.push(url);
      if(url === '/api/shots/list') return { ok: true, shots: stored.slice() };
      if(url === '/api/shots/remove'){
        const gone = new Set(body.ids);
        stored = stored.filter(x => !gone.has(x.id));
        return { ok: true };
      }
      return { ok: true };
    },
    toast(){} }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: preview }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'shotflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  const ns = mod.namespace;
  ns.SHOTS.list = stored.slice();
  preview.value = { kind: 'image', id: 'b', shot: true, src: '/shotimg?id=b' };

  await ns.shotPreviewDelete();
  assert.equal(ns.SHOTDEL.id, 'b', '第一下只该把这张标成待确认');
  assert.equal(calls.filter(u => u === '/api/shots/remove').length, 0, '第一下绝不能真删');

  await ns.shotPreviewDelete();
  assert.equal(ns.SHOTDEL.id, '', '真删之后待确认要清掉');
  assert.equal(calls.filter(u => u === '/api/shots/remove').length, 1, '第二下才删');
  assert.equal(ns.SHOTS.list.some(x => x.id === 'b'), false, '删完这张要从列表消失');
});

test('待确认状态被换图作废（翻走再回来又回到「删除」）', async () => {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  const vue = stub({ Vue: { reactive: (x) => x, shallowRef: (x) => ({ value: x }) } }, context);
  const preview = { value: null };
  const app = stub({ S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){} }, context);
  const net = stub({ api: async () => ({ ok: true, shots: [] }), toast(){} }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: preview }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'shotflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  const ns = mod.namespace;
  ns.SHOTS.list = [{ id: 'a' }, { id: 'b' }];
  preview.value = { kind: 'image', id: 'a', shot: true, src: '/shotimg?id=a' };
  await ns.shotPreviewDelete();
  assert.equal(ns.SHOTDEL.id, 'a', '先进入待确认');
  ns.shotPreviewNav(1);
  assert.equal(ns.SHOTDEL.id, '', '翻页之后待确认必须作废（否则回来点一下就真删了）');
});

test('点确认以外的地方要撤回待确认（再点删除又回到两步的第一步）', async () => {
  const context = vm.createContext({ console, Promise, setTimeout, Date, JSON, window: {} });
  const vue = stub({ Vue: { reactive: (x) => x, shallowRef: (x) => ({ value: x }) } }, context);
  const preview = { value: null };
  const calls = [];
  let stored = [{ id: 'a' }, { id: 'b' }];
  const app = stub({ S: { info: {} }, refresh(){}, closeSheet(){}, pageSheetVue(){}, tab(){},
    dialog(){}, setTab(){}, paneDirty(){}, statsNow(){} }, context);
  const net = stub({
    api: async (url, body) => {
      calls.push(url);
      if(url === '/api/shots/list') return { ok: true, shots: stored.slice() };
      if(url === '/api/shots/remove'){
        const gone = new Set(body.ids);
        stored = stored.filter(x => !gone.has(x.id));
        return { ok: true };
      }
      return { ok: true };
    },
    toast(){} }, context);
  const time = stub({ relTime(){ return '刚刚' } }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){} }, context);
  const files = stub({ attachmentPreview: preview }, context);
  const dom = stub({ esc: (s) => s }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'shotflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './app.js': app, './netflow.js': net, './timeflow.js': time,
    './sheetflow.js': sheet, './filesflow.js': files, './domutil.js': dom,
  }[name]));
  await mod.evaluate();
  const ns = mod.namespace;
  ns.SHOTS.list = stored.slice();
  preview.value = { kind: 'image', id: 'b', shot: true, src: '/shotimg?id=b' };

  await ns.shotPreviewDelete();
  assert.equal(ns.SHOTDEL.id, 'b', '先进入待确认');
  ns.shotPreviewDisarm();
  assert.equal(ns.SHOTDEL.id, '', '点别处要撤回成「删除」');
  await ns.shotPreviewDelete();
  assert.equal(calls.filter(u => u === '/api/shots/remove').length, 0,
    '撤回之后再点第一下仍然只是进入待确认，不能直接删');
  assert.equal(ns.SHOTDEL.id, 'b');
});
