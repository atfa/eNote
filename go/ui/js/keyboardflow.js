// go/ui/js/keyboardflow.js — 键盘设置（新）的状态与动作。逐项迁移，本文件先落第 1 项。
//
// 循环依赖安全（契约同 js/imesetflow.js）：顶层只声明函数，toast / V 只在函数体里读。
//
// 状态源一律是系统 secure settings 的现读接口，不在 settings.json 另存一份（存了会漂）。
// 桥是「拉」式接口，调用方在 computed 里显式读 V.tick 纪元号才重算。
import { toast } from './netflow.js'
import { V, Vue } from './vue.js'

/* 把「系统里到底有没有启用自家键盘」与「当前默认键盘是谁」合成一个状态，
   给「键盘与系统」页顶部那张状态卡用。旧页只有两行布尔文案，看不出该做什么。 */
function imeStatus() {
  const on = imeOn();
  const selected = imeSelected();
  if (!on) return { key: 'off', title: '还没启用', detail: '系统输入法列表里没有「懒得记」。点下面第一项去启用，启用后会自动设为默认键盘。' };
  if (!selected) return { key: 'on-not-default', title: '已启用，但不是默认键盘', detail: '别的 app 里打不出懒得记键盘。点下面第二项把它设为默认。' };
  return { key: 'ready', title: '已启用，当前默认键盘', detail: '在任意输入框唤起键盘即可使用。' };
}

function imeOn() {
  try { return !!(window.Android && Android.imeOn && Android.imeOn()); } catch { return false; }
}

function imeSelected() {
  try { return !!(window.Android && Android.imeSelected && Android.imeSelected()); } catch { return false; }
}

/* 打开系统的输入法设置页（启用/禁用键盘在那里）。 */
function imeSystemSettings() {
  if (!window.Android || !Android.openImeSystemSettings) { toast('只在 app 内可用'); return; }
  Android.openImeSystemSettings();
}

/* 把自家键盘设为默认（不动启用列表）。vivo 上写完 secure settings 后当前焦点窗口
   往往不立刻换键盘，所以另给一个「去输入框试一下」的提示，而不是假装成功。 */
function imeMakeDefault() {
  if (!window.Android || !Android.imeSetDefault) { toast('只在 app 内可用'); return; }
  Android.imeSetDefault();
  V.tick++;
  toast(imeSelected() ? '已设为默认键盘' : '系统没立刻切过来 · 可在输入框里长按切换键手动选');
}

/* 回切目标清单：可作为「从键盘横滑借用文字键盘」目标的其它键盘。
   返回 [{id,label,pkg}]，已排除自家。 */
function imeTargets() {
  try {
    const raw = window.Android && Android.imeTargets ? Android.imeTargets() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

function imeTarget() {
  try { return (window.Android && Android.imeTarget && Android.imeTarget()) || ''; } catch { return ''; }
}

/* 选中一个回切目标。旧实现在切换时会先让键盘服务 clear 一次观察状态
   （target-setting-changed），否则新的目标要等下一次键盘收起才生效；
   这里保留同一行为，由 Java 侧的 setImeTarget 之后前端提示用户重开键盘。 */
function setImeTarget(id) {
  if (!window.Android || !Android.setImeTarget) { toast('只在 app 内可用'); return; }
  Android.setImeTarget(id || '');
  V.tick++;
  toast(id ? '回切目标已更新' : '已清空回切目标');
}

/* 「键盘与系统」页的三个动作分派。放进 flow 而不是视图里：闸门①b 要求模板里的
   @click 目标出现在 window 的导出表上（HOST_KEYS 收窄的宿主），视图内的局部函数
   在模板里点得到、但闸门解析不到，等于给「点了没反应」留了口子。 */
function imeAction(key) {
  if (key === 'enable' || key === 'settings') imeSystemSettings();
  else if (key === 'default') imeMakeDefault();
}

/* 选中 / 取消选中回切目标。再点一次当前项＝清空。 */
function imePickTarget(id) {
  setImeTarget(id === imeTarget() ? '' : id);
}

/* ---- 回切服务（无障碍）----
   开关的语义不是「保存一个偏好」，而是「现在这个能力能不能用」：
   打开＝让它处于可用状态（不可用时立即重新拉起），关闭＝不再尝试。
   状态源是 A11yLifecycle 的现读状态，不另存。 */
function returnReady() {
  try { return !!(window.Android && Android.returnReady && Android.returnReady()); } catch { return false; }
}

function returnStateText() {
  try { return (window.Android && Android.returnStateText && Android.returnStateText()) || '暂时无法确认'; }
  catch { return '暂时无法确认'; }
}

/* 点开关：当前不可用 → 立即重新拉起；已可用 → 打开系统无障碍设置让用户自行关闭
   （app 无法直接关闭无障碍服务，那是系统设置里的授权）。 */
function toggleReturn() {
  if (!window.Android) { toast('只在 app 内可用'); return; }
  if (returnReady()) { openA11ySettings(); return; }
  if (Android.reviveReturn) Android.reviveReturn();
  V.tick++;
  toast('正在重新拉起回切服务');
}

function openA11ySettings() {
  if (!window.Android || !Android.openA11ySettings) { toast('只在 app 内可用'); return; }
  Android.openA11ySettings();
}

export { imeStatus, imeOn, imeSelected, imeSystemSettings, imeMakeDefault,
         imeTargets, imeTarget, setImeTarget, imeAction, imePickTarget,
         returnReady, returnStateText, toggleReturn, openA11ySettings };

/* ---- 悬浮面板 ----
   面板 12 个槽位（上排 0-5、下排 6-11）每个都能换动作。旧实现是「先画一张面板示意图，
   点某个键弹系统对话框选动作」：示意图本身不可改、选择器是原生 AlertDialog、也看不出
   哪些键改过。这里改成表格化的槽位列表：每格显示当前键面字符，点开换成动作菜单，
   改过的格子标「已改」，可以单格或全部恢复默认。 */
function floatingPanel() {
  try { return !!(window.Android && Android.floatingPanel && Android.floatingPanel()); } catch { return false; }
}

function setFloatingPanel(on) {
  if (!window.Android || !Android.setFloatingPanel) { toast('只在 app 内可用'); return; }
  Android.setFloatingPanel(!!on);
  V.tick++;
}

function quickSlots() {
  try {
    const raw = window.Android && Android.quickSlots ? Android.quickSlots() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

function quickChoices() {
  try {
    const raw = window.Android && Android.quickChoices ? Android.quickChoices() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

function setQuickSlot(slot, id) {
  if (!window.Android || !Android.setQuickSlot) { toast('只在 app 内可用'); return; }
  Android.setQuickSlot(slot, id);
  V.tick++;
}

function resetQuickSlot(slot) {
  if (!window.Android || !Android.resetQuickSlot) { toast('只在 app 内可用'); return; }
  Android.resetQuickSlot(slot);
  V.tick++;
}

function resetAllQuickSlots() {
  if (!window.Android || !Android.resetAllQuickSlots) { toast('只在 app 内可用'); return; }
  Android.resetAllQuickSlots();
  V.tick++;
}

/* 正在编辑哪个槽位（-1 = 没在选）。放在模块级而不是视图里：
   模板里的 @click 目标必须能在 window 的导出表上解析到，视图内的局部函数闸门看不到。 */
const quickPicking = Vue.reactive({ slot: -1 });

function quickOpenPicker(slot) {
  quickPicking.slot = quickPicking.slot === slot ? -1 : slot;
}

function quickChoose(id) {
  if (quickPicking.slot < 0) return;
  setQuickSlot(quickPicking.slot, id);
  quickPicking.slot = -1;
}

function quickResetPicked() {
  if (quickPicking.slot < 0) return;
  resetQuickSlot(quickPicking.slot);
  quickPicking.slot = -1;
}

export { floatingPanel, setFloatingPanel, quickSlots, quickChoices,
         setQuickSlot, resetQuickSlot, resetAllQuickSlots,
         quickPicking, quickOpenPicker, quickChoose, quickResetPicked };

/* ---- 按键反馈 / 拼音纠错 / 语音 / 润色 ----
   这几项都是纯读写开关，一次取回全部标志位（keyboardFlags），写走白名单
   setKeyboardFlag。旧实现每个开关一趟原生读写，这里合成一次往返。 */
function keyboardFlags() {
  try {
    const raw = window.Android && Android.keyboardFlags ? Android.keyboardFlags() : '{}';
    return JSON.parse(raw || '{}') || {};
  } catch { return {}; }
}

/* value 是布尔（开关）或整数（润色档位）。 */
function setKeyboardFlag(key, value) {
  if (!window.Android || !Android.setKeyboardFlag) { toast('只在 app 内可用'); return; }
  Android.setKeyboardFlag(key, typeof value === 'boolean' ? (value ? 1 : 0) : Number(value) || 0);
  V.tick++;
}

function polishPrompt(level) {
  try {
    const raw = window.Android && Android.polishPrompt ? Android.polishPrompt(level) : '{}';
    return JSON.parse(raw || '{}') || {};
  } catch { return {}; }
}

function setPolishPrompt(level, rules) {
  if (!window.Android || !Android.setPolishPrompt) { toast('只在 app 内可用'); return; }
  Android.setPolishPrompt(level, rules || '');
  V.tick++;
}

function resetPolishPrompts() {
  if (!window.Android || !Android.resetPolishPrompts) { toast('只在 app 内可用'); return; }
  Android.resetPolishPrompts();
  V.tick++;
}

/* 正在编辑哪一档提示词（0 = 没在编辑）与编辑中的草稿。
   草稿放在模块级：textarea 是受控的（:value.attr + @input），草稿必须活过重渲染，
   否则每敲一个字都会被 flags 的 tick 重置回原值。 */
const promptEditing = Vue.reactive({ level: 0, draft: '' });

function promptOpen(level) {
  if (promptEditing.level === level) { promptEditing.level = 0; return; }
  const info = polishPrompt(level);
  promptEditing.level = level;
  promptEditing.draft = info.edited || info.shipped || '';
}

function promptDraft(text) {
  promptEditing.draft = text == null ? '' : text;
}

function promptSave(level) {
  setPolishPrompt(level, promptEditing.draft);
  promptEditing.level = 0;
  promptEditing.draft = '';
}

function promptReset(level) {
  setPolishPrompt(level, '');
  promptEditing.level = 0;
  promptEditing.draft = '';
}

export { keyboardFlags, setKeyboardFlag, polishPrompt, setPolishPrompt, resetPolishPrompts,
         promptEditing, promptOpen, promptDraft, promptSave, promptReset };

/* 麦克风权限：请求 + 现读。桥上的 askMic 结果走 window.micResult，
   已有监听（voiceflow.js）负责刷新，这里只负责发起。 */
function askMic() {
  if (!window.Android || !Android.askMic) { toast('只在 app 内可用'); return; }
  Android.askMic();
}

function micGranted() {
  try { return !!(window.Android && Android.micGranted && Android.micGranted()); } catch { return false; }
}

export { askMic, micGranted };

/* ---- 键盘外观与分栏 ----
   9 个参数一次读全（keyboardLook），写入走白名单 setKeyboardLook。
   每个写入都会让 Java 侧重建正在运行的键盘：字号与间距是视图的 final 字段，
   只 reload 槽位不够（旧页注释里记过这个坑）。 */
function keyboardLook() {
  try {
    const raw = window.Android && Android.keyboardLook ? Android.keyboardLook() : '{}';
    return JSON.parse(raw || '{}') || {};
  } catch { return {}; }
}

function setKeyboardLook(key, value) {
  if (!window.Android || !Android.setKeyboardLook) { toast('只在 app 内可用'); return; }
  Android.setKeyboardLook(key, Number(value) || 0);
  V.tick++;
}

function keyboardPalette() {
  try {
    const raw = window.Android && Android.keyboardPalette ? Android.keyboardPalette() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

export { keyboardLook, setKeyboardLook, keyboardPalette };

/* 拖动中的草稿：滑块 @input 只更新这里（示意与数字跟着动），@change 才写回 Java。
   直接每次 input 都写会触发 rebuildKeyboard，滑一次重建几十次。 */
const lookDraft = Vue.reactive({});
function lookPreview(key, value) {
  lookDraft[key] = Number(value) || 0;
  V.tick++;
}
/* 合并草稿与已存值：草稿优先，写回后清掉。 */
function lookMerged() {
  const base = keyboardLook();
  for (const k of Object.keys(lookDraft)) base[k] = lookDraft[k];
  return base;
}

export { lookDraft, lookPreview, lookMerged };

/* ---- 个人词典 ----
   词条只存本地（PersonalDictionary），一次读全再在前端筛。上限 800 条，一页够用。 */
function dictionaryEntries() {
  try {
    const raw = window.Android && Android.dictionaryEntries ? Android.dictionaryEntries() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

/* 写操作：新增后清空草稿由视图侧的 reactive 负责，这里只发桥与刷新纪元。 */
function dictAdd(text, spellings) {
  const clean = String(text || '').trim();
  if (!clean) return;
  if (!(window.Android && Android.dictionaryPut)) { toast('只在 app 内可用'); return; }
  Android.dictionaryPut(clean, String(spellings || '').trim());
  V.tick++;
  toast('已加入词典');
}

function dictDelete(text) {
  if (!(window.Android && Android.dictionaryDelete)) return;
  Android.dictionaryDelete(String(text || ''));
  V.tick++;
}

/* 清掉英文/中文学习表。误学的词（例如 cd 被学成 cdc）只存在这里，个人词典单独保留。 */
function clearLearnedWords() {
  if (!(window.Android && Android.clearLearnedWords)) return;
  Android.clearLearnedWords();
  V.tick++;
  toast('已清除学习记录');
}

function dictClear() {
  if (!(window.Android && Android.dictionaryClear)) return;
  Android.dictionaryClear();
  V.tick++;
  toast('词典已清空');
}

/* ---- 第零排 ----
   10 个槽位与可选动作清单。写操作走 setKeyboardRow0 / resetKeyboardRow0。 */
function keyboardRow0() {
  try {
    const raw = window.Android && Android.keyboardRow0 ? Android.keyboardRow0() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

function keyboardRow0Choices() {
  try {
    const raw = window.Android && Android.keyboardRow0Choices ? Android.keyboardRow0Choices() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

/* 选中哪个槽位由 flow 持有，模板里点的是宿主函数。 */
const row0Picking = Vue.reactive({ slot: -1 });
function row0OpenPicker(slot) { row0Picking.slot = Number(slot); V.tick++; }
function row0Choose(id) {
  if (row0Picking.slot < 0 || !(window.Android && Android.setKeyboardRow0)) return;
  Android.setKeyboardRow0(row0Picking.slot, String(id));
  V.tick++;
}
function row0ResetPicked() {
  if (row0Picking.slot < 0 || !(window.Android && Android.resetKeyboardRow0)) return;
  Android.resetKeyboardRow0(row0Picking.slot);
  V.tick++;
}
/* 全部 10 格恢复默认：逐格调一次桥，桥本身是幂等的。 */
function row0ResetAll() {
  if (!(window.Android && Android.resetKeyboardRow0)) return;
  for (let slot = 0; slot < 10; slot++) Android.resetKeyboardRow0(slot);
  V.tick++;
  toast('第零排已恢复默认');
}

/* ---- 字母键符号 ----
   26 个字母各两个符号。选择某个字母后才拉它的候选清单（候选表很大，不必一次全取）。 */
function keySymbols() {
  try {
    const raw = window.Android && Android.keySymbols ? Android.keySymbols() : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

function symbolChoices(letter) {
  try {
    const raw = window.Android && Android.symbolChoices ? Android.symbolChoices(letter) : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

const symbolPicking = Vue.reactive({ letter: '' });
function symbolOpenPicker(letter) { symbolPicking.letter = String(letter || ''); V.tick++; }
/* 当前生效的符号（自定义优先，否则内置）。 */
function currentSymbols(letter) {
  try {
    const raw = window.Android && Android.currentKeySymbols ? Android.currentKeySymbols(letter) : '[]';
    const list = JSON.parse(raw || '[]');
    return Array.isArray(list) ? list : [];
  } catch { return []; }
}

/* 加入一个符号：追加到末尾，已在集合里则忽略。 */
function symbolChoose(symbol) {
  if (!symbolPicking.letter || !(window.Android && Android.setKeySymbols)) return;
  const list = currentSymbols(symbolPicking.letter);
  if (list.indexOf(String(symbol)) >= 0) return;
  list.push(String(symbol));
  Android.setKeySymbols(symbolPicking.letter, list.join(' '));
  V.tick++;
}

/* 删掉集合里的一个符号。删空就是没有符号（长按不出候选）。 */
function symbolRemove(symbol) {
  if (!symbolPicking.letter || !(window.Android && Android.setKeySymbols)) return;
  const list = currentSymbols(symbolPicking.letter).filter(s => s !== String(symbol));
  Android.setKeySymbols(symbolPicking.letter, list.join(' '));
  V.tick++;
}
function symbolResetPicked() {
  if (!symbolPicking.letter || !(window.Android && Android.resetKeySymbols)) return;
  Android.resetKeySymbols(symbolPicking.letter);
  V.tick++;
}

/* ---- 回切与自动恢复 ---- */
function keeperStatus() {
  try { return (window.Android && Android.keeperStatus ? Android.keeperStatus() : '') || '未知'; }
  catch { return '未知'; }
}

export { dictionaryEntries, dictAdd, dictDelete, dictClear, clearLearnedWords, keyboardRow0, keyboardRow0Choices, row0Picking, row0OpenPicker,
         row0Choose, row0ResetPicked, row0ResetAll, keySymbols, symbolChoices, symbolPicking, symbolOpenPicker,
         symbolChoose, symbolRemove, currentSymbols, symbolResetPicked, keeperStatus };
