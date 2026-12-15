/* 附件预览（S3 步骤 16）：图片 / 音频 / 视频 / 其他 四种形态，从 filesflow.js 搬来。
   数据源是 filesflow.js 的 attachmentPreview 浅引用（那里只管「开哪个」，这里只管「怎么画」）。

   图片这一支不在这里画，交给 components/image-zoom.js 与 components/image-pager.js：项目里
   两个看图入口（笔记详情点附件、截图整理点缩略图）都开本组件，于是缩放手势只有一份实现。
   截图那一侧多一层 ImagePager（左右翻页 + 相邻张跟着手指滑），笔记附件不带 preview.shot，
   走的就是单张的 ImageZoom。

   音频走 <audio controls>，并且 setup 里 watch shell.sheet.on —— 弹层一关（on 变 false）就立刻
   pause：弹层 v-if 移除元素之前，Vue 的卸载钩子和 DOM 摘除之间还有一帧，光靠元素被摘掉不会停声音。
   视频走 <video controls>（Android 里内联播，不弹全屏播放器）；文档类（pdf/docx/xlsx…）
   交给系统应用：预览层里只放一个「用其他应用打开」按钮（H.openAttachmentNative），
   不在 WebView 里渲染 pdf。图片加载失败时显示「无法预览」，不显示破图。 */
import { Vue } from '../vue.js'
import { shell } from '../shell.js'
import { Ico } from '../components/leaf.js'
import { ImageZoom } from '../components/image-zoom.js'
import { ImagePager } from '../components/image-pager.js'
import { attachmentPreview } from '../filesflow.js'

const { computed, inject, ref, watch, onBeforeUnmount } = Vue

export const AttachmentPreviewView = {
  name: 'AttachmentPreviewView',
  components: { Ico, ImageZoom, ImagePager },
  setup(){
    const H = inject('H');
    const preview = computed(() => attachmentPreview.value);
    const failed = ref(false);
    const audio = ref(null);

    /* 换一张图（翻页 / 从别的入口再开）：上一次的「无法预览」要跟着清掉，
       否则新图还没加载完就先显示成无法预览。 */
    watch(() => attachmentPreview.value && attachmentPreview.value.src, function(){ failed.value = false });

    watch(() => shell.sheet.on, function(on){
      if(!on){
        const a = audio.value;
        if(a){ a.pause(); if(a.src){ try{ a.currentTime = 0 }catch{} } }
      }
    });
    onBeforeUnmount(function(){
      const a = audio.value;
      if(a){ a.pause(); if(a.src){ try{ a.currentTime = 0 }catch{} } }
    });

    const isPicked = function(){
      const p = attachmentPreview.value;
      return !!(p && p.shot && H.shotSel[p.id]);
    };
    const delArmed = computed(() => {
      const p = attachmentPreview.value;
      return !!(p && p.shot && H.shotDelId === p.id);
    });

    /* 待确认期间，点「确认」以外任何地方都要把它撤回成「删除」：
       挂一个 document 级 pointerdown（捕获阶段，先于按钮自己的点击），
       点到「删除 / 确认」按钮上的那一下不算「外面」，确认才落得下去。
       只撤回、不拦事件：用户点「选择」时该选还是选，只是那个红按钮先退回原样。 */
    function onOutside(e){
      const btn = document.getElementById('shotPrevDel');
      if(btn && (btn === e.target || btn.contains(e.target))) return;
      H.shotPreviewDisarm();
    }
    watch(delArmed, function(on){
      if(on) document.addEventListener('pointerdown', onOutside, true);
      else document.removeEventListener('pointerdown', onOutside, true);
    });
    onBeforeUnmount(function(){
      document.removeEventListener('pointerdown', onOutside, true);
    });

    const ocrOpen = ref(false);
    /* 换附件时把展开状态收起来：上一张的原文不该直接顶在新图上。 */
    watch(() => attachmentPreview.value && attachmentPreview.value.id,
      function(){ ocrOpen.value = false });

    /* 展开后把原文块的标题滚到吸顶头部下方：按钮在图片下方，长原文展开后需要让
       起点落在可见区；收起不动滚动位置。 */
    function toggleOcr(){
      ocrOpen.value = !ocrOpen.value;
      if(!ocrOpen.value) return;
      Vue.nextTick(function(){
        const head = document.querySelector('.aocr-head');
        const panel = head && head.closest('.sheet .panel');
        if(!head || !panel) return;
        const top = panel.querySelector('.ptop');
        const sticky = top ? top.getBoundingClientRect().height : 0;
        const headTop = head.getBoundingClientRect().top;
        const panelTop = panel.getBoundingClientRect().top;
        if(headTop < panelTop + sticky || headTop + head.getBoundingClientRect().height > panel.getBoundingClientRect().bottom)
          panel.scrollTop += headTop - (panelTop + sticky);
      });
    }

    return { H, preview, failed, audio, ocrOpen, toggleOcr,
      /* 识别原文：只有图片附件才有（noteOcr 来自 /api/attachments 或笔记的 ocrText）。
         默认收起，点一下展开——原文动辄几百字，不该一开预览就挤满屏。 */
      hasOcr: computed(function(){
        const p = attachmentPreview.value;
        return !!(p && p.kind === 'image' && p.noteOcr && String(p.noteOcr).trim());
      }),
      /* 截图预览专属的翻页、选中角标与三按钮。笔记附件预览不带 preview.shot，这些都不画。 */
      shotMode: computed(() => !!(attachmentPreview.value && attachmentPreview.value.shot)),
      picked: computed(isPicked),
      /* 删除是两步：SHOTDEL.id 等于当前这张时按钮才是「确认」。
         换图会把它清掉（shotflow 的 setShotPreview），所以翻走再回来又回到「删除」。 */
      delArmed,
      nav(dir){ H.shotPreviewNav(dir) },
      toggle(){ H.shotPreviewPick(!isPicked()) }
    };
  },
  template: `
    <div v-if="preview" class="attachment-preview" :data-kind="preview.kind">
      <p class="amiss" v-if="failed">无法预览</p>
      <image-pager v-else-if="preview.shot && preview.kind === 'image'"
                   :src="preview.src" :alt="preview.name || '截图'"
                   :prev-src="preview.prevSrc || ''" :next-src="preview.nextSrc || ''"
                   @error="failed = true" @nav="nav"/>
      <image-zoom v-else-if="preview.kind === 'image'" :src="preview.src"
                  :alt="preview.name || '图片附件'" @error="failed = true"/>
      <audio v-else-if="preview.kind === 'audio'" ref="audio" controls preload="metadata" :src="preview.src"></audio>
      <video v-else-if="preview.kind === 'video'" ref="audio" controls preload="metadata" playsinline
             :src="preview.src"></video>
      <div v-else class="anative">
        <span class="anative-glyph"><ico n="file"/></span>
        <span class="anative-name">{{ preview.name || '附件' }}</span>
        <button class="anative-open" @click="H.openAttachmentNative(preview)">
          <ico n="share"/>用其他应用打开
        </button>
      </div>
      <span v-if="preview.role" class="chip">{{ preview.role }}</span>
      <!-- 识别原文：AI 整理会改写正文、删掉发件人之类的东西，这里给的是 OCR 出来的原字。
           默认收起，避免一开预览就被大段文字挤满。 -->
      <div class="aocr" v-if="hasOcr">
        <button type="button" class="aocr-head" :aria-expanded="ocrOpen"
                @click="toggleOcr"><ico n="scan"/>识别原文
          <span class="aocr-chev" :class="{on: ocrOpen}">›</span></button>
        <pre class="aocr-body" v-if="ocrOpen">{{ preview.noteOcr }}</pre>
      </div>
      <!-- 已选中的角标：绿色园勾，压在图片右上角。它跟着「选择 / 不选」立即出现与消失，
           用户不用回头看底部按钮的文案才知道这张是什么状态。 -->
      <span class="shotpick" v-if="shotMode && picked" aria-label="已选中"><ico n="check"/></span>
      <!-- 截图预览底部的三按钮（左到右）：删除 / 选择 / 不选。
           选中那张时中间按钮变成「取消选择」，点它即取消 —— 一个位置只承担一件事，
           不会出现「选择」和「不选」两个按钮同时可点、分不清该点哪个。 -->
      <div class="shotacts" v-if="shotMode">
        <button class="sa del" :class="{armed: delArmed}" id="shotPrevDel"
                @click="H.shotPreviewDelete()"><ico n="trash"/><span>{{ delArmed ? '确认' : '删除' }}</span></button>
        <button class="sa pick" :class="{on: picked}" id="shotPrevPick"
                :aria-pressed="picked" @click="toggle()"><ico n="check"/><span>{{ picked ? '取消选择' : '选择' }}</span></button>
        <button class="sa none" id="shotPrevNone" :disabled="!picked"
                @click="H.shotPreviewPick(false)"><ico n="x"/><span>不选</span></button>
      </div>
    </div>
  `
}
