import { Vue } from '../vue.js'
import { shell } from '../shell.js'
import { Ico } from '../components/leaf.js'
import { attachmentPreview } from '../filesflow.js'

export const AttachmentPreviewView = {
  name: 'AttachmentPreviewView',
  components: { Ico },
  setup(){
    const preview = Vue.computed(() => attachmentPreview.value);
    const failed = Vue.ref(false);
    const audio = Vue.ref(null);
    Vue.watch(() => shell.sheet.on, shown => {
      if (!shown && audio.value) audio.value.pause();
    });
    Vue.onBeforeUnmount(() => {
      if (audio.value && !audio.value.paused) audio.value.pause();
    });
    return { preview, failed, audio };
  },
  template: `
<div class="attachment-preview" v-if="preview">
  <p class="amiss" v-if="failed" role="status">{{ preview.kind === 'image' ? '无法显示这张图片' : '无法播放这段媒体' }}</p>
  <img v-else-if="preview.kind === 'image'" :src="preview.src" :alt="preview.name || '图片附件'" @error="failed = true">
  <audio v-else-if="preview.kind === 'audio'" ref="audio" :src="preview.src" :aria-label="preview.name || '音频附件'" controls preload="metadata" @error="failed = true"></audio>
  <video v-else-if="preview.kind === 'video'" ref="audio" :src="preview.src" :aria-label="preview.name || '视频附件'" controls playsinline preload="metadata" @error="failed = true"></video>
  <div v-else class="anative">
    <ico n="clipfile"/>
    <b>{{ preview.name || preview.typeLabel || '文件附件' }}</b>
    <span>{{ preview.typeLabel || '文件' }} · 请在 Android App 中用本机应用打开</span>
  </div>
  <span v-if="preview.role" class="chip">{{ preview.role }}</span>
</div>`
};
