/**
 * AiCode Vue WebView 组件库入口。
 *
 * 依赖 vue.global.prod.js 暴露的全局 Vue；样式来自 /__aicode/ui.css 与 theme.css，
 * 与设置页 Compose 组件同一套尺寸和排版。用法：
 *
 *   <script src="/__aicode/vue.global.prod.js"></script>
 *   <script src="/__aicode/aicode-ui-vue.js"></script>
 *   const app = Vue.createApp({...});
 *   app.use(AicodeUI);
 *   app.mount('#app');
 */
import type { AicodeUI } from './types';
import { renderMarkdown } from './markdown';
import { ICONS } from './icons';
import AicodeBadge from './components/AicodeBadge.vue';
import AicodeCard from './components/AicodeCard.vue';
import AicodeGroup from './components/AicodeGroup.vue';
import AicodeRow from './components/AicodeRow.vue';
import AicodeField from './components/AicodeField.vue';
import AicodeSegmented from './components/AicodeSegmented.vue';
import AicodeButton from './components/AicodeButton.vue';
import AicodeEmpty from './components/AicodeEmpty.vue';
import AicodeMarkdown from './components/AicodeMarkdown.vue';
import AicodeIconButton from './components/AicodeIconButton.vue';
import AicodeSwipeRow from './components/AicodeSwipeRow.vue';
import AicodeSwitch from './components/AicodeSwitch.vue';
import AicodeInput from './components/AicodeInput.vue';
import AicodeTextarea from './components/AicodeTextarea.vue';
import AicodeSelect from './components/AicodeSelect.vue';
import AicodeDivider from './components/AicodeDivider.vue';
import AicodeInfoRow from './components/AicodeInfoRow.vue';
import AicodeBottomSheet from './components/AicodeBottomSheet.vue';
import AicodeDialog from './components/AicodeDialog.vue';

const components: Record<string, unknown> = {
  AicodeBadge,
  AicodeCard,
  AicodeGroup,
  AicodeRow,
  AicodeField,
  AicodeSegmented,
  AicodeButton,
  AicodeEmpty,
  AicodeMarkdown,
  AicodeIconButton,
  AicodeSwipeRow,
  AicodeSwitch,
  AicodeInput,
  AicodeTextarea,
  AicodeSelect,
  AicodeDivider,
  AicodeInfoRow,
  AicodeBottomSheet,
  AicodeDialog
};

const AicodeUI: AicodeUI = {
  install(app: unknown) {
    const target = app as { component(name: string, component: unknown): void };
    Object.keys(components).forEach((name) => {
      target.component(name, components[name]);
    });
  },
  renderMarkdown,
  icons: ICONS,
  components
};

window.AicodeUI = AicodeUI;
