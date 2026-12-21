#!/usr/bin/env node
/**
 * 插件 hook 事件的同步与对账：事实源是宿主 Kotlin 的 `HookEventSpec` 枚举。
 *
 *   node scripts/sync-hook-events.mjs           把枚举写进 plugin.schema.json 与 hooks.md 的事件表
 *   node scripts/sync-hook-events.mjs --check   只比对不写；CI 用，任何不一致退出码 1
 *
 * 对账项：
 *   1. plugin.schema.json 的 $defs.hookEvent.enum == 枚举事件名（按枚举顺序）
 *   2. docs hooks.md 「只读观察事件」表（标记区块内）== observe 事件（按枚举顺序）
 *   3. host.d.ts 的 PluginObservationPayloads 键：含全部 deliverToPage 事件，且只含 observe 事件
 *   4. prompts/70-skills-and-mcp.md 提到枚举里的每一个事件（新增事件忘改提示词会在这里被拦）
 */

import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const SPEC_KT = 'app/src/main/java/com/aicode/feature/plugin/domain/HookEventSpec.kt';
const SCHEMA = 'plugins/schema/plugin.schema.json';
const HOOKS_MD = 'docs-site/docs/advanced/plugin/hooks.md';
const HOST_DTS = 'plugins/sdk/types/host.d.ts';
const PROMPTS_MD = 'app/src/main/assets/prompts/70-skills-and-mcp.md';
const START = '<!-- hook-events:start -->';
const END = '<!-- hook-events:end -->';

function parseSpecs(source) {
  const body = source.slice(source.indexOf(') {') + 3, source.indexOf('companion object'));
  const specs = [];
  const pattern = /^\s{4}([A-Z_]+)\(([\s\S]*?)\)\s*[;,]\s*(?=\n|$)/gm;
  for (const match of body.matchAll(pattern)) {
    const [, constant, args] = match;
    const event = args.match(/^\s*"([^"]+)"/)?.[1];
    const summary = args.match(/summary\s*=\s*"((?:[^"\\]|\\.)*)"/)?.[1];
    if (!event || !summary) {
      throw new Error(`无法解析 HookEventSpec.${constant}：缺少 event 或 summary`);
    }
    const mode = /PluginHookModes\.TRANSFORM/.test(args)
      ? 'transform'
      : /PluginHookModes\.REVIEW/.test(args) ? 'review' : 'observe';
    specs.push({ constant, event, mode, deliverToPage: /deliverToPage\s*=\s*true/.test(args), summary });
  }
  if (specs.length === 0) throw new Error(`未从 ${SPEC_KT} 解析到任何事件，正则可能已失效`);
  return specs;
}

function renderObserveTable(specs) {
  const rows = specs
    .filter((spec) => spec.mode === 'observe')
    .map((spec) => `| \`${spec.event}\` | ${spec.summary} |`);
  return ['| 事件 | 时机 |', '| --- | --- |', ...rows].join('\n');
}

function replaceBlock(text, block) {
  const start = text.indexOf(START);
  const end = text.indexOf(END);
  if (start < 0 || end < 0 || end < start) throw new Error(`${HOOKS_MD} 缺少 ${START} / ${END} 标记区块`);
  return `${text.slice(0, start)}${START}\n${block}\n${text.slice(end)}`;
}

function extractBlock(text) {
  const start = text.indexOf(START);
  const end = text.indexOf(END);
  return start >= 0 && end > start ? text.slice(start + START.length, end).trim() : null;
}

function readSchemaEnum(raw) {
  const start = raw.indexOf('"hookEvent": {');
  if (start < 0) throw new Error(`${SCHEMA} 缺少 $defs.hookEvent`);
  const enumStart = raw.indexOf('"enum": [', start);
  const enumEnd = raw.indexOf(']', enumStart);
  return [...raw.slice(enumStart, enumEnd).matchAll(/"([^"]+)"/g)].map((match) => match[1]).filter((key) => key !== 'enum');
}

/** 只替换枚举数组的文本区间，保持 schema 其余格式化不动。 */
function replaceSchemaEnum(raw, events) {
  const start = raw.indexOf('"hookEvent": {');
  const enumStart = raw.indexOf('"enum": [', start);
  const enumEnd = raw.indexOf(']', enumStart);
  const lineStart = raw.lastIndexOf('\n', enumStart) + 1;
  const indent = raw.slice(lineStart, enumStart);
  const items = events.map((event) => `${indent}  ${JSON.stringify(event)}`).join(',\n');
  return `${raw.slice(0, enumStart)}"enum": [\n${items}\n${indent}]${raw.slice(enumEnd + 1)}`;
}

function observationPayloadKeys() {
  const source = readFileSync(join(root, HOST_DTS), 'utf8');
  const body = source.slice(source.indexOf('export interface PluginObservationPayloads'));
  const section = body.slice(0, body.indexOf('\n}'));
  return new Set([...section.matchAll(/^\s*'([a-z][\w.]*)'\s*:/gm)].map((match) => match[1]));
}

function diff(actual, expected, label) {
  if (actual === expected) return [];
  const actualLines = actual.split('\n');
  const expectedLines = expected.split('\n');
  return [`${label} 不一致（实际 ${actualLines.length} 行 / 期望 ${expectedLines.length} 行），请运行 node scripts/sync-hook-events.mjs`];
}

function main() {
  const checkOnly = process.argv.includes('--check');
  const specs = parseSpecs(readFileSync(join(root, SPEC_KT), 'utf8'));
  const events = specs.map((spec) => spec.event);
  const problems = [];

  // 1. schema 枚举
  const schemaPath = join(root, SCHEMA);
  const schemaRaw = readFileSync(schemaPath, 'utf8');
  const currentEnum = readSchemaEnum(schemaRaw);
  if (currentEnum.length === 0) {
    problems.push(`${SCHEMA} 的 hookEvent.enum 为空`);
  } else if (currentEnum.join('\n') !== events.join('\n')) {
    if (checkOnly) {
      const missing = events.filter((event) => !currentEnum.includes(event));
      const stale = currentEnum.filter((event) => !events.includes(event));
      problems.push(`${SCHEMA} 的 hookEvent 枚举与 HookEventSpec 不一致：缺少 ${JSON.stringify(missing)}，多余 ${JSON.stringify(stale)}`);
    } else {
      writeFileSync(schemaPath, replaceSchemaEnum(schemaRaw, events));
      console.log(`已写入 ${SCHEMA} 的 hookEvent 枚举（${events.length} 项）`);
    }
  }

  // 2. 文档事件表
  const hooksPath = join(root, HOOKS_MD);
  const hooksRaw = readFileSync(hooksPath, 'utf8');
  const table = renderObserveTable(specs);
  const currentTable = extractBlock(hooksRaw);
  if (currentTable === null) {
    problems.push(`${HOOKS_MD} 缺少 ${START} / ${END} 标记区块`);
  } else if (currentTable !== table) {
    if (checkOnly) {
      problems.push(...diff(currentTable, table, `${HOOKS_MD} 只读观察事件表`));
    } else {
      writeFileSync(hooksPath, replaceBlock(hooksRaw, table));
      console.log(`已写入 ${HOOKS_MD} 只读观察事件表（${specs.filter((s) => s.mode === 'observe').length} 行）`);
    }
  }

  // 3. host.d.ts 类型键
  const payloadKeys = observationPayloadKeys();
  const pageEvents = specs.filter((spec) => spec.deliverToPage).map((spec) => spec.event);
  const missingTypes = pageEvents.filter((event) => !payloadKeys.has(event));
  const observeEvents = new Set(specs.filter((spec) => spec.mode === 'observe').map((spec) => spec.event));
  const foreignKeys = [...payloadKeys].filter((key) => !observeEvents.has(key));
  if (missingTypes.length) problems.push(`${HOST_DTS} 的 PluginObservationPayloads 缺少页面可投递事件的类型：${missingTypes.join(', ')}`);
  if (foreignKeys.length) problems.push(`${HOST_DTS} 的 PluginObservationPayloads 含非 observe 事件：${foreignKeys.join(', ')}`);

  // 4. 提示词覆盖：精确名或父前缀通配（`chat.*`）出现即可；提示词里提到的陈旧事件名也要拦
  const prompts = readFileSync(join(root, PROMPTS_MD), 'utf8');
  const wildcards = [...prompts.matchAll(/`([a-z]+(?:\.[a-z_]+)*)\.\*`/g)].map((match) => match[1]);
  const undocumented = events.filter(
    (event) => !prompts.includes(`\`${event}\``) && !wildcards.some((prefix) => event.startsWith(`${prefix}.`))
  );
  if (undocumented.length) problems.push(`${PROMPTS_MD} 未提到事件（可写精确名或父前缀通配）：${undocumented.join(', ')}`);
  const specSet = new Set(events);
  const knownPrefixes = ['app', 'chat', 'workspace', 'plugin', 'agent', 'provider', 'backup'];
  const stale = [...new Set(
    [...prompts.matchAll(/`((?:app|chat|workspace|plugin|agent|provider|backup)(?:\.[a-z_]+)+)`/g)].map((match) => match[1])
  )].filter((name) => !specSet.has(name));
  if (stale.length) problems.push(`${PROMPTS_MD} 提到了 HookEventSpec 里不存在的事件：${stale.join(', ')}`);

  if (problems.length) {
    console.error('插件 hook 事件不一致：');
    problems.forEach((problem) => console.error(`\n${problem}`));
    process.exit(1);
  }
  console.log(`插件 hook 事件一致：${specs.length} 个事件（observe ${observeEvents.size}，页面可投递 ${pageEvents.length}）`);
}

main();
