/**
 * AiCode 插件页面组件库的类型声明，同时是两个入口的类型来源：
 *
 * - `@jieapi/plugin-sdk/ui`：`import { AicodeUI, AicodeButton } from '@jieapi/plugin-sdk/ui'`
 *   的运行时类型，与 `plugins/sdk/dist/ui/index.mjs` 的导出一一对应。
 * - `@jieapi/plugin-sdk/page/vue`：把同名组件并入 Vue 的 `GlobalComponents`，
 *   让 Volar / vue-tsc 在模板里补全 `<AicodeButton>`、`<aicode-button>` 等标签与它们的 props。
 *
 * `vue` 仅用于类型；页面构建时 `vue` 由宿主的 `/__aicode/vue.global.prod.js` 提供。
 */

import type {
  ComponentOptionsMixin,
  ComputedOptions,
  DefineComponent,
  EmitsOptions,
  MethodOptions,
} from 'vue';
import type { AicodeUI as AicodeUIContract } from './aicode/types';

export type { PermissionRequest, PermissionDecision, PluginObservationPayloads } from './host';

export type AicodeOption = { label: string; value: string };

type AicodeComponent<Props, Emits extends EmitsOptions> = DefineComponent<
  Props,
  {},
  {},
  ComputedOptions,
  MethodOptions,
  ComponentOptionsMixin,
  ComponentOptionsMixin,
  Emits
>;

interface AicodeBadgeProps {
  text?: string;
  kind?: string;
}

interface AicodeGroupProps {
  title?: string;
  collapsible?: boolean;
  /** 支持 `v-model:expanded`。 */
  expanded?: boolean;
}

interface AicodeRowProps {
  title?: string;
  subtitle?: string;
  badge?: string;
  badgeKind?: string;
  /** `AicodeUI.icons` 中的图标名。 */
  icon?: string;
  chevron?: boolean;
  selectable?: boolean;
  selected?: boolean;
}

interface AicodeFieldProps {
  label?: string;
}

interface AicodeSegmentedProps {
  modelValue?: string;
  options?: AicodeOption[];
  disabled?: boolean;
}

interface AicodeButtonProps {
  /** 同 `aicode-button-{variant}` 的样式变体。 */
  variant?: string;
  compact?: boolean;
  disabled?: boolean;
}

interface AicodeEmptyProps {
  text?: string;
}

interface AicodeMarkdownProps {
  text?: string;
}

interface AicodeIconButtonProps {
  /** 无障碍标签，同时用于 title。 */
  label?: string;
}

interface AicodeSwipeRowProps {
  disabled?: boolean;
  actionText?: string;
}

interface AicodeSwitchProps {
  modelValue?: boolean;
  disabled?: boolean;
}

interface AicodeInputProps {
  modelValue?: string;
  placeholder?: string;
  disabled?: boolean;
  type?: string;
}

interface AicodeTextareaProps {
  modelValue?: string;
  placeholder?: string;
  disabled?: boolean;
}

interface AicodeSelectProps {
  modelValue?: string;
  options?: AicodeOption[];
  disabled?: boolean;
}

interface AicodeDividerProps {
  flat?: boolean;
}

interface AicodeInfoRowProps {
  label?: string;
  value?: string;
}

interface AicodeBottomSheetProps {
  modelValue?: boolean;
  title?: string;
}

interface AicodeDialogProps {
  modelValue?: boolean;
  title?: string;
  message?: string;
  confirmText?: string;
  cancelText?: string;
  confirmDisabled?: boolean;
}

export const AicodeBadge: DefineComponent<AicodeBadgeProps>;
export const AicodeCard: DefineComponent;
export const AicodeGroup: AicodeComponent<AicodeGroupProps, {
  'update:expanded': (expanded: boolean) => void;
}>;
export const AicodeRow: AicodeComponent<AicodeRowProps, {
  click: (event: MouseEvent) => void;
}>;
export const AicodeField: DefineComponent<AicodeFieldProps>;
export const AicodeSegmented: AicodeComponent<AicodeSegmentedProps, {
  'update:modelValue': (value: string) => void;
}>;
export const AicodeButton: AicodeComponent<AicodeButtonProps, {
  click: (event: MouseEvent) => void;
}>;
export const AicodeEmpty: DefineComponent<AicodeEmptyProps>;
export const AicodeMarkdown: DefineComponent<AicodeMarkdownProps>;
export const AicodeIconButton: AicodeComponent<AicodeIconButtonProps, {
  click: (event: MouseEvent) => void;
}>;
export const AicodeSwipeRow: AicodeComponent<AicodeSwipeRowProps, {
  delete: () => void;
}>;
export const AicodeSwitch: AicodeComponent<AicodeSwitchProps, {
  'update:modelValue': (value: boolean) => void;
}>;
export const AicodeInput: AicodeComponent<AicodeInputProps, {
  'update:modelValue': (value: string) => void;
}>;
export const AicodeTextarea: AicodeComponent<AicodeTextareaProps, {
  'update:modelValue': (value: string) => void;
}>;
export const AicodeSelect: AicodeComponent<AicodeSelectProps, {
  'update:modelValue': (value: string) => void;
}>;
export const AicodeDivider: DefineComponent<AicodeDividerProps>;
export const AicodeInfoRow: DefineComponent<AicodeInfoRowProps>;
export const AicodeBottomSheet: AicodeComponent<AicodeBottomSheetProps, {
  'update:modelValue': (value: boolean) => void;
}>;
export const AicodeDialog: AicodeComponent<AicodeDialogProps, {
  'update:modelValue': (value: boolean) => void;
  confirm: () => void;
  cancel: () => void;
}>;

/** `app.use(AicodeUI)` 注册全部组件；`components` / `icons` / `renderMarkdown` 可单独使用。 */
export const AicodeUI: AicodeUIContract;

/** 组件库内置的 SVG 图标集合，键为图标名，值为 `<svg>` 字符串。 */
export const ICONS: Record<string, string>;

/** 把 Markdown 渲染为 HTML 字符串，样式由 ui.css 中的 `.aicode-markdown` 规则提供。 */
export const renderMarkdown: (text: string) => string;

declare module 'vue' {
  export interface GlobalComponents {
    AicodeBadge: typeof AicodeBadge;
    AicodeCard: typeof AicodeCard;
    AicodeGroup: typeof AicodeGroup;
    AicodeRow: typeof AicodeRow;
    AicodeField: typeof AicodeField;
    AicodeSegmented: typeof AicodeSegmented;
    AicodeButton: typeof AicodeButton;
    AicodeEmpty: typeof AicodeEmpty;
    AicodeMarkdown: typeof AicodeMarkdown;
    AicodeIconButton: typeof AicodeIconButton;
    AicodeSwipeRow: typeof AicodeSwipeRow;
    AicodeSwitch: typeof AicodeSwitch;
    AicodeInput: typeof AicodeInput;
    AicodeTextarea: typeof AicodeTextarea;
    AicodeSelect: typeof AicodeSelect;
    AicodeDivider: typeof AicodeDivider;
    AicodeInfoRow: typeof AicodeInfoRow;
    AicodeBottomSheet: typeof AicodeBottomSheet;
    AicodeDialog: typeof AicodeDialog;
  }
}
