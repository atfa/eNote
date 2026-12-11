// Run with: node --experimental-vm-modules tools/local_model_ui_test.js
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const js = path.join(__dirname, '../go/ui/js');

async function fixture(publishedDir) {
  let state = {state: 'idle'};
  let ocrState = {state: 'idle'};
  const engineCalls = [];
  const calls = [], timers = [];
  const dir = '/private/saf-import';
  const settings = {provider: 'local', localModelDir: dir};
  const S = {settings: {provider: 'local'}};
  const context = vm.createContext({
    window: {Android: {
      pickModelFolder(){ state = {state: 'picking'}; },
      modelImportState(){
        return JSON.stringify(publishedDir ? Object.assign({dir: publishedDir}, state) : state);
      },
      pickOcrModelFolder(){ ocrState = {state: 'picking'}; },
      ocrModelImportState(){ return JSON.stringify(ocrState); },
      setOcrEngine(name){ engineCalls.push(name); },
      engineCalls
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
    // Go 那边 settingsPatch 会把改动并进 settings 再回给你；桩子必须照做，
    // 否则 ocrflow 读回来还是旧引擎，「已经是 paddle 就不重复发」这条测不出来。
    if (url === '/api/settings') Object.assign(settings, body);
    return {ok: true, settings, status: {available: true, modelName: 'lazytype-polish', prepared: true},
      reply: body?.action === 'test' ? '你好！' : undefined};
  }});
  const leaf = stub({Ico: {}, KvRow: {}, OcrReady: {}});
  const load = (file) => new vm.SourceTextModule(fs.readFileSync(path.join(js, file), 'utf8'), {context});
  const flow = load('localllmflow.js');
  // ocrflow 用真的（卡片里的开关/导入按钮都走它），只把 vue/app/net 换成桩。
  const ocrflow = load('ocrflow.js');
  const blocks = load('components/blocks.js');
  // 先把 ocrflow 自己求值出来：测试要直接调它的 setOcrEngine/importOcrModel，
  // 拿不到 namespace 就只能测卡片模板里的字符串了。
  await ocrflow.link(name => ({'./vue.js': vue, './app.js': app, './netflow.js': net})[name]);
  await ocrflow.evaluate();
  await blocks.link(name => ({'../vue.js': vue, './vue.js': vue, './app.js': app,
    './netflow.js': net, '../localllmflow.js': flow, '../ocrflow.js': ocrflow, './leaf.js': leaf})[name]);
  await blocks.evaluate();
  const {setup, template} = blocks.namespace.SettingsLocalCard;
  const card = setup();
  // 「本地 OCR」卡是另一个组件：引擎开关/导入按钮在它身上，必须单独 setup 一份。
  const ocrCard = blocks.namespace.SettingsOcrCard.setup();
  const ocrapi = ocrflow.namespace;   // 模块对象上没有导出，导出在 namespace 里
  return {card, ocrCard, template, calls, S, settings, ocr: ocrapi, engineCalls, async step(next){
    state = next;
    assert.ok(timers.length, 'polling is still active');
    timers.shift()();
    await Promise.resolve();
  },
  /* 上面那个 step 推的是 MNN 导入的状态；PP-OCR 的进度是另一个状态机，走这个。 */
  async stepOcr(next){
    ocrState = next;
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

// ---------------------------------------------------------------- OCR 引擎开关

// 引擎开关要通知 Java 作废它的 settings.json 缓存，否则这一轮识别还用旧引擎：
// 文件是 Go 写的、Java 读的是缓存，没人叫它一声它就看不见改动。
test('switching the OCR engine saves the setting and tells Java to drop its cache', async () => {
  const f = await fixture();
  const ocrflow = f.ocr;
  await ocrflow.setOcrEngine('paddle');
  assert.deepEqual(f.calls.map(([url, body]) => [url, JSON.stringify(body)]),
    [['/api/settings', '{"ocrEngine":"paddle"}']]);
  assert.deepEqual(f.engineCalls, ['paddle']);
  assert.equal(f.ocrCard.ocr.busy, false);
  await ocrflow.setOcrEngine('paddle');   // 已经是 paddle：不再发请求
  assert.equal(f.calls.length, 1);
});

// 导入完必须把目录和引擎一起写回：只写目录的话用户点了导入却还在用 vivo，
// 现象是「导入了但没变快 / 没变准」，最难猜。
test('importing a model directory switches the engine to paddle', async () => {
  const f = await fixture();
  const ocrflow = f.ocr;
  const pending = ocrflow.importOcrModel();
  assert.equal(f.ocrCard.ocr.busy, true);
  await f.stepOcr({state: 'picking'});
  await f.stepOcr({state: 'copying', done: 1, total: 2});
  await f.stepOcr({state: 'done', dir: '/storage/emulated/0/Download/enote-ppocr-tiny'});
  await pending;
  assert.deepEqual(f.calls.map(([url, body]) => [url, JSON.stringify(body)]),
    [['/api/settings', '{"ocrModelDir":"/storage/emulated/0/Download/enote-ppocr-tiny","ocrEngine":"paddle"}']]);
  assert.equal(f.ocrCard.ocr.busy, false);
  assert.equal(f.ocrCard.ocr.error, '');
});

test('cancelling the model picker leaves the engine alone', async () => {
  const f = await fixture();
  const pending = f.ocr.importOcrModel();
  await f.stepOcr({state: 'cancelled'});
  await pending;
  assert.equal(f.calls.length, 0);
  assert.equal(f.ocrCard.ocr.busy, false);
});
