/* 截图图片翻页器：左右滑动时前一张滑出、后一张滑入，松手越过阈值就翻页。

   为什么要单独成组件：ImageZoom 只管「一张图 + 缩放/平移」，它不持有相邻张的图。
   翻页要「连贯」就必须在拖动过程中把邻居也画出来、跟着手指一起移，所以需要一个
   持有 3 张幻灯片和一条轨道的容器。两者分工：
   - ImageZoom：手势识别 + 单张的缩放/平移；未放大时把横向位移用 drag 事件报上来；
   - ImagePager：根据 drag 平移整条轨道，根据 swipe 决定翻页还是回弹。

   轨道是相对视口做绝对定位的三张幻灯片（prev / cur / next），位移只改 track 的
   transform，不改布局 —— 每帧只是一次合成层位移，不触发布局与绘制。

   翻页提交的顺序是「先把轨道瞬移回 0，再通知父组件换图」：两者在同一帧内完成
   （Vue 的 patch 在微任务里，早于下一次绘制），所以用户看到的是新图稳稳停在中间，
   不会出现「旧图闪一帧」或「相邻图闪进来」。
   CSS 里的变量与时长全部走 tokens（--d3 / --ease），和全应用其余动画同一套曲线。 */
import { Vue } from '../vue.js'
import { ImageZoom } from './image-zoom.js'

const { ref, nextTick, onBeforeUnmount } = Vue

export const ImagePager = {
  name: 'ImagePager',
  components: { ImageZoom },
  props: {
    src: { type: String, required: true },
    alt: { type: String, default: '图片' },
    prevSrc: { type: String, default: '' },
    nextSrc: { type: String, default: '' }
  },
  emits: ['error', 'nav'],
  setup(props, { emit }){
    const track = ref(null);
    let dx = 0;             // 当前拖动位移（px）
    let dir = 0;            // 正在动画的目标方向，0 = 没在翻页
    let animating = false;

    function setX(x, animate){
      const el = track.value;
      if(!el) return;
      el.style.transition = animate ? 'transform var(--d3) var(--ease)' : 'none';
      el.style.transform = 'translate3d(' + x + 'px,0,0)';
    }
    function viewportWidth(){
      const el = track.value;
      return el ? el.clientWidth : 0;
    }
    /* 拖动过程中的位移。到头（没有上一张 / 下一张）时给 0.3 的阻尼：
       手指仍能拉动一点，但松手必然回弹，用户能从手感上看出「这边没有了」。 */
    function onDrag(delta){
      if(animating) return;
      const damp = (delta > 0 && !props.prevSrc) || (delta < 0 && !props.nextSrc);
      dx = damp ? delta * 0.3 : delta;
      setX(dx, false);
    }
    function onSwipe(direction){
      if(animating) return;
      const target = direction > 0 ? !!props.nextSrc : (direction < 0 ? !!props.prevSrc : false);
      if(!target){ dx = 0; setX(0, true); return }
      animating = true;
      dir = direction;
      setX(direction > 0 ? -viewportWidth() : viewportWidth(), true);
    }
    function onTransitionEnd(e){
      if(!animating || (e && e.propertyName && e.propertyName !== 'transform')) return;
      animating = false;
      const d = dir; dir = 0; dx = 0;
      setX(0, false);
      emit('nav', d);
    }
    function reset(){ animating = false; dir = 0; dx = 0; setX(0, false) }

    nextTick(function(){ setX(0, false) });
    onBeforeUnmount(reset);

    return { track, onDrag, onSwipe, onTransitionEnd, reset,
      onImgError(){ emit('error') } };
  },
  template: `
    <div class="imgpager">
      <div class="imgtrack" ref="track" @transitionend="onTransitionEnd">
        <div class="imgslide prev" v-if="prevSrc"><img :src="prevSrc" alt="" draggable="false"></div>
        <div class="imgslide cur">
          <image-zoom :src="src" :alt="alt" @error="onImgError" @drag="onDrag" @swipe="onSwipe"/>
        </div>
        <div class="imgslide next" v-if="nextSrc"><img :src="nextSrc" alt="" draggable="false"></div>
      </div>
    </div>
  `
}
