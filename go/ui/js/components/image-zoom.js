/* 图片查看器（唯一的图片预览组件）：一张图 + 手势。

   为什么要单独抽出来：项目里有两个地方要看图 —— 笔记详情里点附件、截图整理里点缩略图。
   两处以前各画各的（一处整页、一处弹层里塞个 <img>），手势要写两遍、样式要修两遍。
   现在两处都走 AttachmentPreviewView，而它画图片时用的就是这个组件；以后再加看图入口
   （OCR 结果、语音笔记里的照片）也只引用它，不再另开一套。

   手势两条：
   - 双指捏合：以两指中点为不动点缩放（图跟着手指走，不是从中心胀开），上限 MAX_SCALE；
   - 单指拖动：只在放大之后平移，范围正好是「放大后超出视口的那一圈」，拖到边就停住，
     不会出现把图拖离屏幕留一片空白。没放大时拖动不动它 —— 那是滚页面的手势，不该抢。
   用 Pointer Events 而不是 touch+mouse 两套：一根手指/一次触摸都统一成 pointerId，
   双指中途抬起一根也能接上继续平移。配合 CSS touch-action:none，浏览器不会抢手势去滚层。
   三个 touch 事件上的 .stop 也不是装饰：第二层弹层开了 draggable，Vant 的拖拽把手在弹层根节点上，
   不拦住冒泡，单指拖图会顺手把整个预览层往下拖走（拖到关）。

   状态不套 reactive：捏合时每帧改 s/x/y，走响应式就等于每帧重渲染一次模板，手指一动就掉帧。
   这里把 view 当普通数据，变换直接写元素 style，动画交给浏览器合成层。 */
import { Vue } from '../vue.js'

const { ref, nextTick, watch } = Vue

const MAX_SCALE = 5;                 // 再大只是把位图糊到屏幕上，没意义
const SWIPE_MIN = 48;                // 横向滑动判定阈值（px）：小于这个距离归为“没动”
const SWIPE_RATIO = 1.2;             // 横向位移要明显大于纵向，否则算斜推，不算翻页
const AXIS_SLOP = 6;                 // 单指未放大时先判方向，避免斜向滚动同时扯动翻页轨道
function clamp(v, lo, hi){ return v < lo ? lo : (v > hi ? hi : v) }
function scrollParent(el){
  if(!el || typeof document === 'undefined' || !document.defaultView) return null;
  const view = document.defaultView;
  for(let n = el.parentElement; n && n !== document.body; n = n.parentElement){
    if(n.scrollHeight <= n.clientHeight + 1) continue;
    const overflow = view.getComputedStyle(n).overflowY;
    if(overflow === 'auto' || overflow === 'scroll') return n;
  }
  return null;
}

export const ImageZoom = {
  name: 'ImageZoom',
  props: {
    src: { type: String, required: true },
    alt: { type: String, default: '图片' }
  },
  emits: ['error', 'swipe', 'drag'],
  setup(props, { emit }){
    const vp = ref(null);             // 不缩放的那一层，几何全按它算
    const img = ref(null);            // 真正被 transform 的那一层
    const view = { s: 1, x: 0, y: 0 };
    const pts = new Map();            // pointerId -> {x,y}，只认按在容器上的手指
    let base = null;                  // 本轮手势起点：单指记落点，双指记两指间距与中点
    let swipe = null;                 // 单指起点；双指一介入就作废（那时是捏合，不是翻页）

    function apply(){
      const i = img.value;
      if(i) i.style.transform = 'translate3d(' + view.x + 'px,' + view.y + 'px,0) scale(' + view.s + ')';
    }
    /* 容器自己不被 transform，rect 恒定；图片未变换时的宽高用 offsetWidth/Height
       （transform 不改布局，这两个值始终是 scale=1 时的尺寸）。 */
    function geom(){
      const w = vp.value, i = img.value;
      if(!w || !i) return null;
      const r = w.getBoundingClientRect();
      return { cx: r.left + r.width / 2, cy: r.top + r.height / 2,
               vw: r.width, vh: r.height, iw: i.offsetWidth, ih: i.offsetHeight };
    }
    // 可平移的量：放大后比视口大的那一半；没放大就是 0
    function slide(size, box, s){ return Math.max(0, (size * s - box) / 2) }
    function pinchBase(){
      const a = Array.from(pts.values());
      const dx = a[1].x - a[0].x, dy = a[1].y - a[0].y;
      return { s: view.s, x: view.x, y: view.y, d0: Math.hypot(dx, dy) || 1,
               mx: (a[0].x + a[1].x) / 2, my: (a[0].y + a[1].y) / 2 };
    }

    function onDown(e){
      pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if(pts.size > 2) return;        // 第三根手指起不算，两指的基准不动，免得画面跳一下
      if(pts.size === 1){
        swipe = { x: e.clientX, y: e.clientY };
        base = { s: view.s, x: view.x, y: view.y, px: e.clientX, py: e.clientY,
                 axis: '', lastY: e.clientY };
      }else{
        swipe = null;
        base = pinchBase();
        /* 双指介入时轨道上可能已经跟着单指滑了一半（drag 已发出去），
           把它拉回 0，否则拾合之后那半截位移永远停在那里。 */
        emit('drag', 0);
      }
    }
    function onMove(e){
      if(!pts.has(e.pointerId)) return;
      pts.set(e.pointerId, { x: e.clientX, y: e.clientY });
      if(!base) return;
      /* 未放大时的单指：先判主轴。竖向交给最近的滚动容器（预览面板），
         横向仍是翻页位移。不抢捏合/放大后的单指平移。 */
      if(pts.size === 1 && view.s <= 1.01){
        const dx = e.clientX - base.px, dy = e.clientY - base.py;
        if(!base.axis){
          if(Math.abs(dx) < AXIS_SLOP && Math.abs(dy) < AXIS_SLOP) return;
          base.axis = Math.abs(dy) > Math.abs(dx) ? 'y' : 'x';
          base.lastY = e.clientY;
          if(base.axis === 'y') swipe = null;
        }
        if(base.axis === 'y'){
          if(!base.scroller) base.scroller = scrollParent(vp.value);
          if(base.scroller) base.scroller.scrollTop -= e.clientY - base.lastY;
          base.lastY = e.clientY;
          return;
        }
      }
      /* 没放大时单指横拖是「翻页」：把位移报给外部（ImagePager 移轨道），
         图片自己不位移 —— 否则图先跟着手指走、松手又跳回去，两张运动叠在一起。
         这一支不需要几何（不改图片 transform），放在 geom() 之前。 */
      if(pts.size === 1 && view.s <= 1.01){ emit('drag', e.clientX - base.px); return }
      const g = geom();
      if(!g) return;
      if(pts.size === 1){
        const mx = slide(g.iw, g.vw, base.s), my = slide(g.ih, g.vh, base.s);
        view.x = clamp(base.x + (e.clientX - base.px), -mx, mx);
        view.y = clamp(base.y + (e.clientY - base.py), -my, my);
      }else{
        const a = Array.from(pts.values());
        const d = Math.hypot(a[1].x - a[0].x, a[1].y - a[0].y) || 1;
        const s = clamp(base.s * d / base.d0, 1, MAX_SCALE);
        const k = s / base.s, fx = (a[0].x + a[1].x) / 2, fy = (a[0].y + a[1].y) / 2;
        const px = slide(g.iw, g.vw, s), py = slide(g.ih, g.vh, s);
        view.s = s;
        view.x = clamp(fx - g.cx - (base.mx - g.cx - base.x) * k, -px, px);
        view.y = clamp(fy - g.cy - (base.my - g.cy - base.y) * k, -py, py);
      }
      apply();
    }
    function onUp(e){
      if(!pts.has(e.pointerId)) return;
      pts.delete(e.pointerId);
      if(pts.size === 1){             // 双指抬一根：平移基准换成留下的那根，不能跳
        const p = Array.from(pts.values())[0];
        base = { s: view.s, x: view.x, y: view.y, px: p.x, py: p.y,
                 axis: '', lastY: p.y };
      }else if(pts.size === 2){ base = pinchBase() }
      else {
        base = null;
        emitSwipe(e);
      }
    }
    /* 翻页手势：只在“没放大”时成立。放大后的单指拖动是平移图片（那是用户想看细节），
       这时再把它当翻页，图片一移到底就跳到下一张，手感是错的。 */
    function emitSwipe(e){
      const s0 = swipe;
      swipe = null;
      if(!s0 || view.s > 1.01) return;
      const dx = e.clientX - s0.x, dy = e.clientY - s0.y;
      /* 没过阈值的也要发一次 dir=0：轨道得回弹到原位，不然图会停在半截。 */
      if(Math.abs(dx) < SWIPE_MIN || Math.abs(dx) < Math.abs(dy) * SWIPE_RATIO){
        emit('swipe', 0);
        return;
      }
      emit('swipe', dx < 0 ? 1 : -1);
    }
    function onCancel(e){
      if(pts.has(e.pointerId)){
        pts.delete(e.pointerId); base = null; swipe = null;
        emit('swipe', 0);
      }
    }

    /* 换图（翻页落地）：手势清零回到「适配」，轨道由 ImagePager 复位。 */
    watch(() => props.src, function(){
      pts.clear(); base = null; swipe = null; view.s = 1; view.x = 0; view.y = 0;
      nextTick(apply);
    });

    return { vp, img, onDown, onMove, onUp, onCancel,
      onImgError(){ emit('error') } };
  },
  template: `
    <div class="imgzoom" ref="vp"
         @touchstart.stop @touchmove.stop @touchend.stop
         @pointerdown="onDown" @pointermove="onMove" @pointerup="onUp" @pointercancel="onCancel">
      <img ref="img" :src="src" :alt="alt" draggable="false" @error="onImgError">
    </div>
  `
}
