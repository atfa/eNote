// settingsRefresh 的动态门禁：二级弹层里的「拉」式状态（如悬浮面板开关）必须跟着重算。
//
// 静态闸门只能看出「函数里读了 shell.sub.on」，看不出三种状态下到底重绘没重绘：
// 没有弹层（不该重绘）、二级弹层打开（键盘设置各项，必须重绘）、设置主页打开
// （重绘并复原 #panel 的滚动位置）。这里把 settingsflow.js 在 vm 里求值出来直接断言。
//
// 跑法：node --experimental-vm-modules --test tools/settings_refresh_test.js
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

async function fixture() {
  const state = {
    paints: 0,
    raf: [],
    panel: { scrollTop: 7 },
    shell: { sheet: { on: false, kind: '' }, sub: { on: false } }
  };
  const context = vm.createContext({
    console, Promise, setTimeout, Date, JSON,
    window: {},
    requestAnimationFrame(fn){ state.raf.push(fn) }
  });
  const vue = stub({
    Vue: { reactive: (x) => x },
    /* 重绘等价于把面板滚回顶部：这样 rAF 里那次复原才验得出来。 */
    sheetPaint(){ state.paints++; state.panel.scrollTop = 0; return Promise.resolve() }
  }, context);
  const shell = stub({ shell: state.shell }, context);
  const sheet = stub({ subSheetVue(){}, closeSubSheet(){}, pageSheetVue(){}, sheetVue(){} }, context);
  const app = stub({
    S: {}, tab: 'notes', prefs: {}, P(){ return {} }, savePrefs(){}, searchNow(){}, setQ(){},
    closeSheet(){}, askDel(){}, refresh(){}, ST: {}, statsNow(){}, pageSheetVue(){},
    render(){}, hbKick(){}
  }, context);
  const dom = stub({ $: (sel) => (sel === '#panel' ? state.panel : null) }, context);
  const net = stub({ api: async () => ({}), toast(){} }, context);
  const mod = new vm.SourceTextModule(fs.readFileSync(path.join(js, 'settingsflow.js'), 'utf8'), { context });
  await mod.link(name => ({
    './vue.js': vue, './shell.js': shell, './sheetflow.js': sheet,
    './app.js': app, './domutil.js': dom, './netflow.js': net
  }[name]));
  await mod.evaluate();
  return { ns: mod.namespace, state };
}

test('没有弹层时不重绘', async () => {
  const f = await fixture();
  f.ns.settingsRefresh();
  assert.equal(f.state.paints, 0);
});

test('二级弹层打开时重绘（键盘设置各项的「拉」式状态跟着变）', async () => {
  const f = await fixture();
  f.state.shell.sub.on = true;
  f.ns.settingsRefresh();
  assert.equal(f.state.paints, 1);
  assert.equal(f.state.raf.length, 0, '二级弹层没有 #panel 可复原');
});

test('设置主页打开时重绘并复原滚动位置', async () => {
  const f = await fixture();
  f.state.shell.sheet.on = true;
  f.state.shell.sheet.kind = 'settings';
  f.ns.settingsRefresh();
  assert.equal(f.state.paints, 1);
  assert.equal(f.state.panel.scrollTop, 0, '重绘把滚动位置清零');
  f.state.raf.forEach(fn => fn());
  assert.equal(f.state.panel.scrollTop, 7, 'rAF 里复原到重绘前的位置');
});
