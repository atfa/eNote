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
  let reloads = 0;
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
      reloadOcrModel(){ reloads++; }
    }},
    setTimeout(fn){ timers.push(fn); }
  });
  const stub = (exports) => new vm.SyntheticModule(Object.keys(exports), function(){
    for (const [name, value] of Object.entries(exports)) this.setExport(name, value);
  }, {context});
  // V 是视图纪元号（blocks.js 的 computed 显式读 V.tick 才参与依赖跟踪），桩子必须导出它。
  const vue = stub({Vue: {reactive: x => x, computed: x => x, inject(){}, onMounted(){}, onUnmounted(){}},
    V: {tick: 0}});
  const app = stub({S});
  // toast 也要导出：localllmflow.js 从 netflow 拿的是 { api, toast }。
  const net = stub({toast(){}, api: async (url, body) => {
    calls.push([url, body]);
    // Go 那边 settingsPatch 会把改动并进 settings 再回给你（回包带的是合并后的设置）。
    if (url === '/api/settings') Object.assign(settings, body);
    return {ok: true, settings, status: {available: true, modelName: 'lazytype-polish', prepared: true},
      reply: body?.action === 'test' ? '你好！' : undefined};
  }});
  const leaf = stub({Ico: {}, KvRow: {}, OcrReady: {}});
  // 离线语音卡住在同一个文件里，blocks.js 因此 import 了 settingsflow.js。
  const sf = stub({VOICEIMP: {busy: false, error: ''}, importVoiceModel(){}});
  const load = (file) => new vm.SourceTextModule(fs.readFileSync(path.join(js, file), 'utf8'), {context});
  const flow = load('localllmflow.js');
  // ocrflow 用真的（卡片里的开关/导入按钮都走它），只把 vue/app/net 换成桩。
  const ocrflow = load('ocrflow.js');
  const blocks = load('components/blocks.js');
  // 先把 ocrflow 自己求值出来：测试要直接调它的 importOcrModel，
  // 拿不到 namespace 就只能测卡片模板里的字符串了。
  await ocrflow.link(name => ({'./vue.js': vue, './app.js': app, './netflow.js': net})[name]);
  await ocrflow.evaluate();
  await blocks.link(name => ({'../vue.js': vue, './vue.js': vue, './app.js': app,
    './netflow.js': net, '../localllmflow.js': flow, '../ocrflow.js': ocrflow, './leaf.js': leaf,
    '../settingsflow.js': sf})[name]);
  await blocks.evaluate();
  const {setup, template} = blocks.namespace.SettingsLocalCard;
  const card = setup();
  // 「本地 OCR」卡是另一个组件：引擎开关/导入按钮在它身上，必须单独 setup 一份。
  const ocrCard = blocks.namespace.SettingsOcrCard.setup();
  const ocrapi = ocrflow.namespace;   // 模块对象上没有导出，导出在 namespace 里
  return {card, ocrCard, template, calls, S, settings, ocr: ocrapi, reloads: () => reloads, async step(next){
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
  assert.match(f.card.importText(), /正在校验模型目录/);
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

// ---------------------------------------------------------------- OCR 模型目录导入

// 引擎开关随 vivo 内置引擎一并删除（OcrRouter 只认 Paddle），ocrEngine 键留在配置里只作兼容，
// 不再影响行为。现在导入唯一剩下的事：写回模型目录并叫 Java 重载模型。
// 目录写进 settings.json 的是 Go，Java 读的是自己的缓存，没人叫它一声它看不见新目录。
test('importing a model directory writes the dir back and makes Java reload the OCR model', async () => {
  const f = await fixture();
  const ocrflow = f.ocr;
  const pending = ocrflow.importOcrModel();
  assert.equal(f.ocrCard.ocr.busy, true);
  await f.stepOcr({state: 'picking'});
  await f.stepOcr({state: 'copying', done: 1, total: 2});
  await f.stepOcr({state: 'done', dir: '/storage/emulated/0/Download/enote-ppocr-tiny'});
  await pending;
  assert.deepEqual(f.calls.map(([url, body]) => [url, JSON.stringify(body)]),
    [['/api/settings', '{"ocrModelDir":"/storage/emulated/0/Download/enote-ppocr-tiny"}']]);
  assert.equal(f.reloads(), 1);
  assert.equal(f.ocrCard.ocr.busy, false);
  assert.equal(f.ocrCard.ocr.error, '');
});

test('cancelling the model picker saves nothing', async () => {
  const f = await fixture();
  const pending = f.ocr.importOcrModel();
  await f.stepOcr({state: 'cancelled'});
  await pending;
  assert.equal(f.calls.length, 0);
  assert.equal(f.reloads(), 0);
  assert.equal(f.ocrCard.ocr.busy, false);
});
