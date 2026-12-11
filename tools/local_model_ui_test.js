// Run with: node --experimental-vm-modules tools/local_model_ui_test.js
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const js = path.join(__dirname, '../go/ui/js');

async function fixture(publishedDir) {
  let state = {state: 'idle'};
  const calls = [], timers = [];
  const dir = '/private/saf-import';
  const settings = {provider: 'local', localModelDir: dir};
  const S = {settings: {provider: 'local'}};
  const context = vm.createContext({
    window: {Android: {
      pickModelFolder(){ state = {state: 'picking'}; },
      modelImportState(){
        return JSON.stringify(publishedDir ? Object.assign({dir: publishedDir}, state) : state);
      }
    }},
    setTimeout(fn){ timers.push(fn); }
  });
  const stub = (exports) => new vm.SyntheticModule(Object.keys(exports), function(){
    for (const [name, value] of Object.entries(exports)) this.setExport(name, value);
  }, {context});
  const vue = stub({Vue: {reactive: x => x, computed: x => x, inject(){}, onMounted(){}, onUnmounted(){}}});
  const app = stub({S});
  const net = stub({api: async (url, body) => {
    calls.push([url, body]);
    return {ok: true, status: {available: true, modelName: 'lazytype-polish', prepared: true}, settings,
      reply: body?.action === 'test' ? '你好！' : undefined};
  }});
  const leaf = stub({Ico: {}, KvRow: {}, OcrReady: {}});
  const load = (file) => new vm.SourceTextModule(fs.readFileSync(path.join(js, file), 'utf8'), {context});
  const flow = load('localllmflow.js');
  const blocks = load('components/blocks.js');
  await blocks.link(name => ({'../vue.js': vue, './vue.js': vue, './app.js': app,
    './netflow.js': net, '../localllmflow.js': flow, './leaf.js': leaf})[name]);
  await blocks.evaluate();
  const {setup, template} = blocks.namespace.SettingsLocalCard;
  const card = setup();
  return {card, template, calls, S, settings, async step(next){
    state = next;
    assert.ok(timers.length, 'polling is still active');
    timers.shift()();
    await Promise.resolve();
  }};
}

test('card exposes import action, waits in the picker, then shows prepared status', async () => {
  const f = await fixture();
  const pending = f.card.importModelFolder();
  for (let i = 0; i < 20; i++) await f.step({state: 'picking'}); // 8 s at 400 ms per poll
  assert.equal(f.card.local.busy, true);
  assert.equal(f.calls.length, 0);
  await f.step({state: 'copying', done: 10, total: 20});
  assert.match(f.card.importText(), /50%/);
  await f.step({state: 'done'});
  await pending;
  assert.deepEqual(f.calls.map(([url, body]) => [url, JSON.stringify(body)]),
    [['/api/llm/local', '{"action":"import"}']]);
  assert.equal(f.card.st().prepared, true);
  assert.equal(f.card.modelText(), 'lazytype-polish');
  assert.doesNotMatch(f.template, /<input\b|诊断|8765|所有文件访问/);
  assert.equal(f.S.settings, f.settings);
  assert.equal(f.card.local.busy, false);
  await f.card.testLocal();
  assert.equal(f.calls[1][1].action, 'test');
  assert.equal(f.card.local.test, '你好！');
});

test('cancelling the native picker unlocks the card without saving or reporting failure', async () => {
  const f = await fixture();
  const pending = f.card.importModelFolder();
  await f.step({state: 'cancelled'});
  await pending;
  assert.equal(f.calls.length, 0);
  assert.equal(f.card.local.error, '');
  assert.equal(f.card.local.busy, false);
});

// 模型已经在 Download 里时，Java 直接公布那个路径（inPlace），import 必须带着它回去：
// 否则后端会把 167 MB 的权重再复制一份进应用私有目录。
test('an in-place model folder is passed to the backend instead of being copied again', async () => {
  const f = await fixture('/storage/emulated/0/Download/qwen-pocket');
  const pending = f.card.importModelFolder();
  await f.step({state: 'done', inPlace: true});
  await pending;
  assert.deepEqual(f.calls.map(([url, body]) => [url, JSON.stringify(body)]),
    [['/api/llm/local',
      '{"action":"import","dir":"/storage/emulated/0/Download/qwen-pocket"}']]);
  assert.equal(f.card.local.error, '');
});
