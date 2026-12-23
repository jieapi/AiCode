#!/usr/bin/env node
/**
 * 对账插件页面主题变量：宿主 `PluginThemeTokens` 输出的 `--aicode-*` 与组件库样式
 * `plugins/page-sdk/src/aicode-ui/ui.css` 引用的变量。
 *
 * 变量名是宿主与插件页面之间的稳定契约：组件库随 npm 发布后，会出现「旧版组件库跑在新宿主」
 * 或反向的组合，宿主少输出一个变量都会让组件丢色。组件库新增变量引用而宿主未输出时在这里被拦；
 * 宿主新增变量不受限制。`ui.css` 内部自己声明的作用域变量（如对话框表单内覆盖的输入框背景）
 * 不属于契约，不计入对账。
 *
 * 用法：node scripts/check-theme-tokens.mjs
 * 退出码：0 一致；1 有未定义的变量引用。
 */

import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const TOKENS_FILE = 'app/src/main/java/com/aicode/feature/plugin/presentation/PluginThemeTokens.kt';
const UI_CSS_FILE = 'plugins/page-sdk/src/aicode-ui/ui.css';

const tokens = readFileSync(join(root, TOKENS_FILE), 'utf8');
const css = readFileSync(join(root, UI_CSS_FILE), 'utf8');

const provided = new Set(
  [...tokens.matchAll(/"(--[a-z0-9-]+)"\s+to\b/g)].map((match) => match[1])
);
if (provided.size === 0) {
  console.error(`未找到主题变量：${TOKENS_FILE}`);
  process.exit(1);
}

const referenced = new Set(
  [...css.matchAll(/var\(\s*(--[a-z0-9-]+)/g)].map((match) => match[1])
);
const declaredInCss = new Set(
  [...css.matchAll(/(--[a-z0-9-]+)\s*:/g)].map((match) => match[1])
);
const missing = [...referenced]
  .filter((name) => !provided.has(name) && !declaredInCss.has(name))
  .sort();

if (missing.length > 0) {
  console.error(`主题变量未由宿主输出，${UI_CSS_FILE} 引用后将取不到值：`);
  for (const name of missing) console.error(`  ${name}`);
  process.exit(1);
}
const contractCount = [...referenced].filter((name) => provided.has(name)).length;
console.log(
  `主题变量对账通过：${UI_CSS_FILE} 引用 ${referenced.size} 个变量，其中 ${contractCount} 个由 PluginThemeTokens 输出`
);
