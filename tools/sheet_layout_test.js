// 子页面/菜单统一容器契约：静态校验（node --experimental-vm-modules --test tools/*_test.js）。
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { test } = require('node:test');

const root = path.join(__dirname, '..');
const read = (rel) => fs.readFileSync(path.join(root, rel), 'utf8');

function cssFiles() {
  const out = [];
  const walk = (dir) => {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const p = path.join(dir, e.name);
      if (e.isDirectory()) walk(p);
      else if (e.name.endsWith('.css')) out.push(fs.readFileSync(p, 'utf8'));
    }
  };
  walk(path.join(root, 'go/ui/css'));
  return out.join('\n').replace(/\/\*[\s\S]*?\*\//g, '');
}

test('子页面容器全宽、无最大宽度、默认 92% 高度、顶部圆角、拖动条与左标题右关闭', () => {
  const css = cssFiles();
  assert.ok(!/max-width\s*:\s*760px/.test(css), '不应再有 760px 最大宽度');
  assert.match(css, /\.sheet \.panel\{[^}]*width:100%;max-width:none[^}]*height:92vh;max-height:92vh/);
  assert.match(css, /\.sheet \.panel\{height:92dvh;max-height:92dvh\}/);
  assert.match(css, /\.sheet \.panel\.menu\{height:auto;max-height:92vh\}/);
  assert.match(css, /\.sheet \.panel\.menu\{max-height:92dvh\}/);
  assert.match(css, /\.sheet \.panel\{[^}]*border-radius:var\(--r3\) var\(--r3\) 0 0/);
  assert.match(css, /\.ptop\{position:sticky;top:0/);
  assert.match(css, /\.phead\{display:flex;align-items:center/);
  assert.match(css, /\.ptitle\{flex:1;min-width:0/);
  assert.match(css, /\.pbody\{padding:[^}]*env\(safe-area-inset-bottom\)[^}]*env\(safe-area-inset-left\)/);
  assert.match(css, /\.grip\{width:100%/);
  assert.match(css, /\.pclose\{flex:none;width:var\(--s6\)|\.pclose\{flex:none;width:32px/);
  assert.ok(!/\.panel\.page \.grip\{display:none\}/.test(css), '子页面不应隐藏拖动条');
  assert.match(css, /\.sheet \.panel\.full\{max-height:100vh;height:100vh\}/);
  assert.match(css, /\.sheet \.panel\.full\{max-height:100dvh;height:100dvh\}/);
  assert.match(css, /\.sheet \.panel\.full\{border:0;border-radius:0\}/);
  assert.match(css, /\.sheet \.panel\.full>\.ptop\{border-radius:0\}/);
  assert.match(css, /\.sheet \.panel\.full>\.ptop\{padding-top:env\(safe-area-inset-top\)\}/);
});

test('遮罩与确认框统一且确认框居中', () => {
  const css = cssFiles();
  const tokens = read('go/ui/css/tokens.css');
  assert.match(tokens, /--scrim:/);
  assert.match(tokens, /--van-overlay-background:var\(--scrim\)/);
  assert.match(css, /\.sheet-ovl\{background:var\(--scrim\)\}/);
  assert.match(css, /\.van-overlay\{-webkit-backdrop-filter:blur\(6px\);backdrop-filter:blur\(6px\)\}/);
  assert.match(tokens, /--van-dialog-width:min\(400px, calc\(100% - var\(--s5\) \* 2\)\)/);
  assert.match(css, /\.enote-dialog\{top:50%/);
  assert.match(css, /@keyframes dlgpop\{0%\{transform:translateY\(-50%\) scale\(\.7\)\}/);
});

test('外壳主层与第二层都用公共头部、拖动条与左右关闭布局', () => {
  const sh = read('go/ui/js/shell.js');
  assert.match(sh, /id="sheet"[\s\S]*?<div class="ptop">[\s\S]*?class="grip" v-on="grip\('sheet'\)"[\s\S]*?class="ptitle" id="sheetTitle"[\s\S]*?class="pclose" @click="H\.closeSheet\(\)"/);
  assert.match(sh, /id="subsheet"[\s\S]*?<div class="ptop">[\s\S]*?class="grip" v-on="grip\('sub'\)"[\s\S]*?class="ptitle" id="subTitle"[\s\S]*?class="pclose" @click="H\.closeSubSheet\(\)"/);
  assert.ok(!/class="iconbtn" aria-label="返回"/.test(sh), '旧返回图标头部已统一替换为左标题右关闭');
  assert.match(sh, /menu: !s\.sheet\.page/);
});

test('全部子页面有标题映射，菜单走自适应高度入口', () => {
  const flow = read('go/ui/js/sheetflow.js');
  const settings = read('go/ui/js/settingsflow.js');
  const mapBody = /var SHEET_TITLES = \{([\s\S]*?)\n\};/.exec(flow);
  assert.ok(mapBody, '缺少 SHEET_TITLES');
  const titles = {};
  for (const m of mapBody[1].matchAll(/(\w+):\s*'([^']+)'/g)) titles[m[1]] = m[2];
  const required = ['noteDetail', 'settings', 'sort', 'clip', 'missed', 'shots', 'folders', 'add',
    'addtodo', 'noteDescription', 'mailDetail', 'attachmentPreview', 'about', 'ai', 'featnote',
    'mail', 'keyboard', 'permissions', 'keyboardSystem', 'keyboardPanel', 'keyboardLook',
    'keyboardFeedback', 'keyboardRepair', 'keyboardPolish', 'keyboardRow0', 'keyboardSymbols',
    'keyboardDictionary', 'keyboardReturn', 'log', 'debug'];
  for (const k of required) assert.ok(titles[k], '缺少标题映射：' + k);
  const migrated = /var KEYBOARD_MIGRATED = \{([\s\S]*?)\n\};/.exec(settings);
  assert.ok(migrated, '缺少 KEYBOARD_MIGRATED');
  for (const m of migrated[1].matchAll(/:\s*'(\w+)'/g)) assert.ok(titles[m[1]], '键盘子页缺少标题：' + m[1]);
  assert.match(flow, /shell\.sub\.title = SHEET_TITLES\[name\] \|\| ''/);
  assert.match(settings, /function sortSheet\(\)\{\s*return sheetVue\('sort'\);\s*\}/);
  assert.match(read('go/ui/js/addflow.js'), /sheetVue\('add', false, 'add'/);
  assert.match(read('go/ui/js/addflow.js'), /sheetVue\('addtodo'\)/);
  assert.match(read('go/ui/js/views/note-description.js'), /sheetVue\('noteDescription', false, '', null,/);
});

test('子页正文不再重复画头部标题 h2', () => {
  const views = fs.readdirSync(path.join(root, 'go/ui/js/views'))
    .filter((f) => /^keyboard-.*\.js$/.test(f))
    .map((f) => 'go/ui/js/views/' + f)
    .concat(['go/ui/js/views/sheets.js', 'go/ui/js/views/note-description.js']);
  for (const f of views) assert.ok(!/<h2/.test(read(f)), f + ' 仍有重复头部 h2');
});
