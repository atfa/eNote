/* 抽屉把手的拖动：向上拖展开到全屏，向下拖过阈值关闭。
 *
 * 为什么单独成模块：主弹层（#sheet）与第二层弹层（#subsheet）结构相同，两边都要这套手势。
 * 把状态留在 shell 里（sheet.dragH / sub.dragH），这里只写「手指怎么变成高度」的算法。
 *
 * 三个量：
 *   base   —— 按下时面板的高度（px）。拖动过程中高度 = base - dy。
 *   dragH  —— 拖动中的实时高度；0 表示不在拖动，让 CSS 决定高度。
 *   full   —— 松手后是否保持全屏。展开后不再回弹，因为「展开看完整内容」是用户意图，
 *             回弹会让人每次都要重新拖一遍。
 *
 * 阈值：
 *   向上：拖到面板高度超过可视区的 88% 就算全屏（与 CSS 里 .panel 的 max-height 一致）。
 *   向下：拖动距离超过面板高度的 22%，或快速下甩（300ms 内超过 80px）就关闭。
 *        只按下移距离判断会漏掉「短促一甩」这个最常见的手势。
 */
import { shell } from './shell.js'
import { closeSheet, closeSubSheet } from './sheetflow.js'

const MIN_PANEL = 180;
const FLICK_MS = 300;
const FLICK_PX = 80;

/* 一次拖动的手势状态。同一时刻只可能有一个把手在被拖，用模块级单例。 */
const drag = { on: false, layer: '', startY: 0, startT: 0, base: 0, moved: false, height: 0 };

function target(layer){ return layer === 'sub' ? shell.sub : shell.sheet; }

/* 面板当前的实际高度：拖动中取 dragH，否则量 DOM。 */
function panelHeight(layer){
  const t = target(layer);
  if (t.dragH > 0) return t.dragH;
  const el = document.getElementById(layer === 'sub' ? 'subpanel' : 'panel');
  return el ? el.getBoundingClientRect().height : 0;
}

function viewportHeight(){
  /* visualViewport 在有软键盘时才是「看得见的高度」；退化到 innerHeight。 */
  const vv = window.visualViewport;
  return Math.round((vv && vv.height) || window.innerHeight || 0);
}

function down(layer, event){
  const point = (event.touches && event.touches[0]) || event;
  if (point == null) return;
  const t = target(layer);
  if (!t.on) return;
  ensureTouchMove();
  drag.on = true;
  drag.layer = layer;
  drag.startY = point.clientY;
  drag.startT = Date.now();
  drag.base = panelHeight(layer);
  drag.moved = false;
  drag.height = drag.base;
  t.dragH = drag.base;
}

function move(event){
  if (!drag.on) return;
  const point = (event.touches && event.touches[0]) || event;
  if (point == null) return;
  const dy = point.clientY - drag.startY;
  if (!drag.moved && Math.abs(dy) < 4) return;
  drag.moved = true;
  if (event.cancelable) event.preventDefault();
  const limit = viewportHeight();
  let height = drag.base - dy;
  if (height < MIN_PANEL) height = MIN_PANEL;
  /* 允许略微超出可视区，松手时按阈值判定全屏，拖动过程有「拉过头」的手感。 */
  if (height > limit + 40) height = limit + 40;
  drag.height = height;
  target(drag.layer).dragH = height;
}

function up(){
  if (!drag.on) return;
  drag.on = false;
  const layer = drag.layer;
  const t = target(layer);
  const height = drag.height;
  const limit = viewportHeight();
  const elapsed = Date.now() - drag.startT;
  const dy = drag.base - height;
  t.dragH = 0;
  if (!drag.moved) return;

  /* 向上拖到接近满屏：展开成全屏并记住。 */
  if (height >= limit * 0.88) {
    t.full = true;
    return;
  }
  /* 向下：距离超过面板高度 22%，或短促下甩，就关闭。 */
  const flicked = elapsed < FLICK_MS && -dy > FLICK_PX;
  const farEnough = drag.base > 0 && (drag.base - height) > drag.base * 0.22;
  if (flicked || farEnough) {
    if (layer === 'sub') closeSubSheet();
    else closeSheet();
    return;
  }
  /* 中间松手：回到原来的高度。已经从全屏拖下来的，退回卡片形态。 */
  if (t.full && height < limit * 0.88) t.full = false;
}

/* 显式绑一次 touchmove（passive:false）。
   Vue 的 @touchmove 在部分 WebView 上按 passive 注册，event.preventDefault() 会被忽略，
   结果拖动面板的同时页面也跟着滚。这里自己 addEventListener，把 passive 明确关掉。
   只在第一次拖动时绑，全局一份。 */
let touchMoveBound = false;
function ensureTouchMove(){
  if (touchMoveBound) return;
  touchMoveBound = true;
  document.addEventListener('touchmove', e => { if (drag.on) move(e); }, { passive: false });
  document.addEventListener('touchend', () => { if (drag.on) up(); }, { passive: true });
  document.addEventListener('touchcancel', () => { if (drag.on) up(); }, { passive: true });
}

/* 面板的 style 绑定：拖动中写死高度，否则交回 CSS。 */
function panelStyle(layer){
  const t = target(layer);
  if (t.dragH > 0) return { height: t.dragH + 'px', maxHeight: t.dragH + 'px' };
  return null;
}

export { drag, down, move, up, panelStyle, panelHeight, ensureTouchMove };
