/**
 * AiCode Vue 页面组件库（`@jieapi/plugin-sdk/ui`）。
 *
 * 页面入口 `app.use(AicodeUI)` 后即可在模板中使用 `aicode-*` 组件，也可按需导入单个组件。
 * `vue` 由宿主提供（`/__aicode/vue.global.prod.js`），构建时映射到 window.Vue；
 * 样式在同目录 ui.css（`@jieapi/plugin-sdk/ui.css`），颜色取自 theme.css 注入的 CSS 变量，
 * 与设置页 Compose 组件同一套尺寸和排版。
 */
import type { AicodeUI as AicodeUIContract } from './types';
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

export {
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

export { renderMarkdown, ICONS };

export const AicodeUI: AicodeUIContract = {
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
