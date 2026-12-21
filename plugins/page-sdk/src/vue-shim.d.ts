/**
 * 单文件组件由构建脚本用 compiler-sfc 编译；类型检查只看默认导出的组件形状。
 * 本文件必须保持为脚本（不含顶层 import / export），通配模块声明才会全局生效。
 */

declare module '*.vue' {
  import type { DefineComponent } from 'vue';
  const component: DefineComponent<Record<string, unknown>, Record<string, unknown>, unknown>;
  export default component;
}
