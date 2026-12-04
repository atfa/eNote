/* 附件预览（S3 步骤 16）：图片 / 音频 / 视频 / 其他 四种形态，从 filesflow.js 搬来。
   数据源是 filesflow.js 的 attachmentPreview 浅引用（那里只管「开哪个」，这里只管「怎么画」）。

   图片这一支不在这里画，交给 components/image-zoom.js：项目里两个看图入口（笔记详情点附件、
   截图整理点缩略图）都开本组件，于是捏合缩放与单指平移也只有一份实现，不会两处各修一遍。

   音频走 <audio controls>，并且 setup 里 watch shell.sheet.on —— 弹层一关（on 变 false）就立刻
   pause：弹层 v-if 移除元素之前，Vue 的卸载钩子和 DOM 摘除之间还有一帧，光靠元素被摘掉不会停声音。
   视频走 <video controls>（Android 里内联播，不弹全屏播放器）；文档类（pdf/docx/xlsx…）
   交给系统应用：预览层里只放一个「用其他应用打开」按钮（H.openAttachmentNative），
   不在 WebView 里渲染 pdf。图片加载失败时显示「无法预览」，不显示破图。 */
import { Vue } from '../vue.js'
import { shell } from '../shell.js'
import { Ico } from '../components/leaf.js'
import { ImageZoom } from '../components/image-zoom.js'
import { attachmentPreview } from '../filesflow.js'

const { computed, inject, ref, watch, onBeforeUnmount } = Vue

export const AttachmentPreviewView = {
  name: 'AttachmentPreviewView',
  components: { Ico, ImageZoom },
  setup(){
    const H = inject('H');
    const preview = computed(() => attachmentPreview.value);
    const failed = ref(false);
    const audio = ref(null);

    /* 换一张图（连点两张缩略图 / 从别的入口再开）：上一次的「无法预览」要跟着清掉，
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

    return { H, preview, failed, audio };
  },
  template: `
    <div v-if="preview" class="attachment-preview" :data-kind="preview.kind">
      <p class="amiss" v-if="failed">无法预览</p>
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
    </div>
  `
}
