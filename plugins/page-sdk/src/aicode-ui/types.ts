/**
 * 组件库公共类型。`AicodeUI`（window.AicodeUI 的形状）由页面桥一侧的 `../aicode/types` 定义，
 * 这里先导入再转发，供组件库内部与外部页面共同引用。
 */
import type { AicodeUI } from '../aicode/types';

export type { AicodeUI };

/** AicodeSegmented / AicodeSelect 的选项。 */
export interface AicodeOption {
  label: string;
  value: string;
}
