/* 行的两步左滑删除：向左滑开露出删除按钮，再一次左滑才真删；滑开后点删除按钮同样要两次
   （第一下变「确认删除」，第二下才删）。笔记行与待办行共用这一份实现，状态是模块级单例
   —— 同一时间只允许一行滑开，滚回顶部或整表刷新都不会把别的行留在半开态。 */
import { Vue } from './vue.js'
const { reactive, ref, computed } = Vue

const MAX = 88
/* 已经滑开的行再左滑多少算「第二次滑」：手指净左移的阈值，与开合阈值同一个量级。 */
const AGAIN = 24
const state = reactive({ key: '', dx: 0, confirm: '' })

function close(){ state.key = ''; state.dx = 0; state.confirm = '' }

/* 切页签、关闭弹层这类「离开这一屏」的动作要收回滑开态：否则再回来时那行还停在
   「确认删除」，下一次误点就是真删。 */
function closeSwipeRow(){ close() }

/* keyOf 返回这一行的唯一键（笔记 id / 笔记 id + 待办 id）；onTap 是未滑开时整行的点击行为，
   onDelete 在确认态第二次点击、或滑开之后再左滑一次时调用。 */
function useSwipeRow(keyOf, onTap, onDelete){
  const dragging = ref(false)
  const touch = { x: 0, y: 0, base: 0, moved: false, scroll: false, on: false, opened: false, left: 0 }
  const offset = computed(() => (state.key === keyOf() ? state.dx : 0))
  const swiped = computed(() => state.key === keyOf() && state.dx < 0)
  const confirm = computed(() => state.confirm === keyOf())

  function down(e){
    const t = e.touches && e.touches[0]
    if(!t) return
    touch.x = t.clientX; touch.y = t.clientY
    touch.base = state.key === keyOf() ? state.dx : 0
    touch.opened = state.key === keyOf() && state.dx < 0
    touch.left = 0
    touch.moved = false; touch.scroll = false; touch.on = true
  }
  function move(e){
    if(!touch.on) return
    const t = e.touches && e.touches[0]
    if(!t) return
    const dx = t.clientX - touch.x, dy = t.clientY - touch.y
    if(!touch.moved && !touch.scroll){
      if(Math.abs(dy) > 8 && Math.abs(dy) > Math.abs(dx)){ touch.scroll = true; touch.on = false; dragging.value = false; return }
      if(Math.abs(dx) > 8 && Math.abs(dx) > Math.abs(dy)){ touch.moved = true; dragging.value = true }
    }
    if(!touch.moved) return
    if(e.cancelable) e.preventDefault()
    if(dx < touch.left) touch.left = dx
    let x = touch.base + dx
    if(x > 0) x = 0
    if(x < -MAX) x = -MAX
    state.key = keyOf(); state.dx = x
    if(x === 0 && state.confirm === keyOf()) state.confirm = ''
  }
  function up(){
    if(!touch.on){ dragging.value = false; return }
    touch.on = false; dragging.value = false
    if(touch.scroll) return
    if(state.key !== keyOf()) return
    /* 已经滑开的行再左滑一次就是确认删除：用户要的「滑一次、再滑一次」在这里落地。
       手势判定只看手指净左移量，不看滑开量 —— 滑开后 base 已经是 -MAX，位移会被夹住。 */
    if(touch.opened && touch.left <= -AGAIN){
      close()
      onDelete()
      return
    }
    if(state.dx <= -40){ state.dx = -MAX }
    else close()
  }
  /* 滑开状态下点行内任何位置（包括链接与提醒按钮）先收回：capture 阶段拦下来，
     否则那一下会同时触发按钮自己的动作。 */
  function tap(e){
    if(touch.moved){ touch.moved = false; return }
    if(touch.scroll){ touch.scroll = false; return }
    if(swiped.value){ close(); return }
    if(onTap) onTap(e)
  }
  /* 行内子控件的点击（勾选框、链接、提醒按钮）在 capture 阶段拦下来：滑开时那一下
     只用来收回行，不会顺带触发子控件自己的动作。 */
  function tapCapture(e){
    if(!swiped.value) return
    close()
    e.stopPropagation()
  }
  function askDelete(){
    if(state.confirm === keyOf()){ close(); onDelete(); return }
    state.key = keyOf(); state.dx = -MAX; state.confirm = keyOf()
  }

  return { offset, swiped, confirm, dragging, down, move, up, tap, tapCapture, askDelete }
}

export { useSwipeRow, closeSwipeRow }
