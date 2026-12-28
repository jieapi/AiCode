#!/usr/bin/env node
/**
 * 主题图标键的同步与对账：事实源是 ThemeIcons.kt 的位置键与 App 源码中用到的 Feather 图形。
 *
 *   node scripts/sync-theme-icons.mjs           把键清单写进 manifest.md 的主题图标键表
 *   node scripts/sync-theme-icons.mjs --check   只比对不写；CI 用，任何不一致退出码 1
 *
 * 对账项：docs-site/docs/advanced/plugin/manifest.md 标记区块内的位置键表与图形键表。
 */

import { readdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const THEME_ICONS_KT = 'app/src/main/java/com/aicode/core/theme/ThemeIcons.kt';
const SOURCE_ROOT = 'app/src/main/java/com/aicode';
const MANIFEST_MD = 'docs-site/docs/advanced/plugin/manifest.md';
const START = '<!-- theme-icons:start -->';
const END = '<!-- theme-icons:end -->';
const GROUP_LABELS = {
  chat: '聊天',
  drawer: '抽屉与文件',
  navigation: '工作台',
  editor: '编辑器',
  settings: '设置'
};

function parseSlotKeys(source) {
  const start = source.indexOf('val STARTUP_THEME_ICON_KEYS');
  const end = source.indexOf('private const val MAX_THEME_ICON_BYTES');
  if (start < 0 || end < 0 || end < start) {
    throw new Error(`无法在 ${THEME_ICONS_KT} 定位图标键定义`);
  }
  const block = source.slice(start, end);
  const keys = [...block.matchAll(/"([a-z][A-Za-z0-9]*(?:\.[a-z][A-Za-z0-9]*)+)"/g)].map((m) => m[1]);
  const unique = [...new Set(keys)];
  if (unique.length === 0) throw new Error(`未从 ${THEME_ICONS_KT} 解析到任何位置键`);
  return unique;
}

function featherIconName(raw) {
  let result = '';
  for (const ch of raw.trim()) {
    if (ch === '_' || ch === ' ' || ch === '-') result += '-';
    else if (ch >= 'A' && ch <= 'Z') result += `-${ch.toLowerCase()}`;
    else if (ch >= '0' && ch <= '9') result += `-${ch}`;
    else result += ch;
  }
  return result.replace(/-+/g, '-').replace(/^-+|-+$/g, '');
}

function walkKt(dir, files = []) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) walkKt(path, files);
    else if (name.endsWith('.kt')) files.push(path);
  }
  return files;
}

function collectGlyphKeys() {
  const sourceDir = join(root, SOURCE_ROOT);
  const glyphs = new Set();
  for (const file of walkKt(sourceDir)) {
    const rel = relative(sourceDir, file).replaceAll('\\', '/');
    if (rel === 'core/ui/FeatherIcons.kt') continue;
    const text = readFileSync(file, 'utf8');
    for (const match of text.matchAll(/FeatherIcons\.([A-Z][A-Za-z0-9]*)/g)) {
      glyphs.add(featherIconName(match[1]));
    }
    for (const match of text.matchAll(/featherIcon\(\s*"([^"]+)"\s*\)/g)) {
      glyphs.add(featherIconName(match[1]));
    }
  }
  const sorted = [...glyphs].filter(Boolean).sort((a, b) => a.localeCompare(b));
  if (sorted.length === 0) throw new Error('未从 App 源码解析到任何 Feather 图形键');
  return sorted;
}

function renderSlotTable(keys) {
  const groups = new Map();
  for (const key of keys) {
    const prefix = key.slice(0, key.indexOf('.'));
    if (!groups.has(prefix)) groups.set(prefix, []);
    groups.get(prefix).push(key);
  }
  const order = [...Object.keys(GROUP_LABELS), ...[...groups.keys()].filter((key) => !(key in GROUP_LABELS)).sort()];
  const rows = order
    .filter((prefix) => groups.has(prefix))
    .map((prefix) => {
      const list = groups.get(prefix).sort((a, b) => a.toLowerCase().localeCompare(b.toLowerCase()));
      return `| ${GROUP_LABELS[prefix] ?? prefix} | ${list.map((key) => `\`${key}\``).join('、')} |`;
    });
  return ['位置键（写进 `icons`；未列出的键不生效）：', '', '| 分类 | 键 |', '| --- | --- |', ...rows].join('\n');
}

function renderGlyphTable(keys) {
  const columns = 4;
  const rows = [];
  for (let i = 0; i < keys.length; i += columns) {
    const cells = keys.slice(i, i + columns).map((key) => `\`${key}\``);
    while (cells.length < columns) cells.push('');
    rows.push(`| ${cells.join(' | ')} |`);
  }
  return [
    `::: details 当前 App 界面用到的图形键（${keys.length} 个；其他 Feather 图标名同样可用，写错的键导入时会校验失败）`,
    '',
    '| 图形键 |  |  |  |',
    '| --- | --- | --- | --- |',
    ...rows,
    '',
    ':::'
  ].join('\n');
}

function renderBlock(slotKeys, glyphKeys) {
  return `${renderSlotTable(slotKeys)}\n\n${renderGlyphTable(glyphKeys)}`;
}

function replaceBlock(text, block) {
  const start = text.indexOf(START);
  const end = text.indexOf(END);
  if (start < 0 || end < 0 || end < start) throw new Error(`${MANIFEST_MD} 缺少 ${START} / ${END} 标记区块`);
  return `${text.slice(0, start)}${START}\n${block}\n${text.slice(end)}`;
}

function extractBlock(text) {
  const start = text.indexOf(START);
  const end = text.indexOf(END);
  return start >= 0 && end > start ? text.slice(start + START.length, end).trim() : null;
}

function main() {
  const checkOnly = process.argv.includes('--check');
  const slotKeys = parseSlotKeys(readFileSync(join(root, THEME_ICONS_KT), 'utf8'));
  const glyphKeys = collectGlyphKeys();
  const block = renderBlock(slotKeys, glyphKeys);
  const manifestPath = join(root, MANIFEST_MD);
  const manifest = readFileSync(manifestPath, 'utf8');
  const current = extractBlock(manifest);
  if (current === null) {
    console.error(`${MANIFEST_MD} 缺少 ${START} / ${END} 标记区块`);
    process.exit(1);
  }
  if (current === block) {
    console.log(`主题图标键一致：位置键 ${slotKeys.length} 个，图形键 ${glyphKeys.length} 个`);
    return;
  }
  if (checkOnly) {
    console.error(`主题图标键与文档不一致，请运行 node scripts/sync-theme-icons.mjs（${MANIFEST_MD}）`);
    process.exit(1);
  }
  writeFileSync(manifestPath, replaceBlock(manifest, block));
  console.log(`已写入 ${MANIFEST_MD} 主题图标键表（位置键 ${slotKeys.length} 个，图形键 ${glyphKeys.length} 个）`);
}

main();
