#!/usr/bin/env node
/**
 * 对账统一宿主 dispatcher 与插件 SDK 的进程侧方法表。
 *
 * 统一 dispatcher 的 `dispatchInternal` 分支是进程侧能力的唯一事实源；
 * `plugins/sdk/types/host.d.ts` 的 `HostMethodMap` 是插件作者看到的声明的唯一事实源。
 *
 * 方法名必须一一对应。字段级对账尽力而为：只覆盖 dispatcher 分支体里逐字段读取 params 的方法
 * （如 fs.*），params 整体透传给 service 解析的方法其字段在 service 内读取，这里不覆盖。
 *
 * 用法：node scripts/check-host-methods.mjs
 * 退出码：0 一致；1 有差异或解析失败。
 */

import { readFileSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const HOST_KT = 'app/src/main/java/com/aicode/feature/plugin/runtime/PluginHostApiDispatcher.kt';
const SDK_DTS = 'plugins/sdk/types/host.d.ts';
const DTS_PATTERN = /^\s*'(host\.[A-Za-z0-9_.]+)'\s*:/gm;
const BRANCH_PATTERN = /^\s*((?:"[A-Za-z][A-Za-z0-9_.]*"\s*,\s*)*"[A-Za-z][A-Za-z0-9_.]*")\s*->/;

function dispatchInternalBody(source) {
  const start = source.indexOf('fun dispatchInternal(');
  if (start < 0) return null;
  // 跳过参数列表：默认参数里可能有 `{ ... }`（如 commandWorkspacePath = { workspaceRoot() }），
  // 不能直接取第一个 `{`，否则会把参数默认值当成函数体。
  const parenStart = source.indexOf('(', start);
  let parenDepth = 0;
  let afterParams = -1;
  for (let i = parenStart; i < source.length; i += 1) {
    if (source[i] === '(') parenDepth += 1;
    else if (source[i] === ')') {
      parenDepth -= 1;
      if (parenDepth === 0) {
        afterParams = i + 1;
        break;
      }
    }
  }
  if (afterParams < 0) return null;
  const bodyStart = source.indexOf('{', afterParams);
  if (bodyStart < 0) return null;
  let depth = 0;
  for (let i = bodyStart; i < source.length; i += 1) {
    if (source[i] === '{') depth += 1;
    else if (source[i] === '}' && --depth === 0) return source.slice(bodyStart, i + 1);
  }
  return null;
}

function branchNames(line) {
  const branch = line.match(BRANCH_PATTERN);
  return branch ? [...branch[1].matchAll(/"([A-Za-z][A-Za-z0-9_.]*)"/g)].map((m) => m[1]) : null;
}

/** 每个分支体里逐字段读取的 params 键；params 整体交给 service 的分支标记为透传。 */
function collectHostParams(body) {
  const params = new Map();
  let current = null;
  const flush = () => {
    if (current) for (const name of current.names) params.set(`host.${name}`, current);
  };
  for (const line of body.split('\n')) {
    const names = branchNames(line);
    if (names) {
      flush();
      current = { names, fields: new Set(), passthrough: false };
    }
    if (!current) continue;
    for (const match of line.matchAll(/params\s*,\s*"([A-Za-z_]+)"|params\["([A-Za-z_]+)"\]/g)) {
      current.fields.add(match[1] ?? match[2]);
    }
    if (/[(,]\s*params\s*\)/.test(line) && !/params\s*,\s*"|params\["/.test(line)) current.passthrough = true;
  }
  flush();
  return params;
}

function collectHostMethods() {
  const source = readFileSync(join(root, HOST_KT), 'utf8');
  const body = dispatchInternalBody(source);
  if (!body) return { methods: new Set(), params: new Map(), error: `未找到 dispatchInternal：${HOST_KT}` };
  const methods = new Set();
  for (const line of body.split('\n')) {
    const names = branchNames(line);
    if (names) names.forEach((name) => methods.add(`host.${name}`));
  }
  return { methods, params: collectHostParams(body), error: null };
}

/** 从 start 处的 `{` 按括号平衡截到匹配的 `}`，返回内部文本。 */
function braceBody(text, start) {
  let depth = 0;
  for (let i = start; i < text.length; i += 1) {
    if (text[i] === '{') depth += 1;
    else if (text[i] === '}' && --depth === 0) return text.slice(start + 1, i);
  }
  return '';
}

/** 顶层字段名：先剥离嵌套 `{...}`，再按 `;` 切分取 `name?:`。 */
function topLevelKeys(body) {
  let flat = '';
  for (let i = 0; i < body.length;) {
    if (body[i] === '{') {
      const nested = braceBody(body, i);
      i += nested.length + 2;
    } else {
      flat += body[i];
      i += 1;
    }
  }
  return new Set(flat.split(';').map((part) => part.match(/^\s*([A-Za-z_]+)\??:/)?.[1]).filter(Boolean));
}

/** HostMethodMap 里内联 `params: { a; b? }` 的顶层键；`NoParams` 为空集，命名类型无法展开则不记录。 */
function collectSdkParams() {
  const source = readFileSync(join(root, SDK_DTS), 'utf8');
  const map = source.slice(source.indexOf('export interface HostMethodMap'));
  const params = new Map();
  for (const entry of map.matchAll(/^\s*'(host\.[A-Za-z0-9_.]+)'\s*:/gm)) {
    const next = map.indexOf("'host.", entry.index + entry[0].length);
    const segment = map.slice(entry.index, next > 0 ? next : undefined);
    const inline = segment.match(/params:\s*\{/);
    if (inline) {
      params.set(entry[1], topLevelKeys(braceBody(segment, inline.index + inline[0].length - 1)));
    } else if (/params:\s*NoParams/.test(segment)) {
      params.set(entry[1], new Set());
    }
  }
  return params;
}

function collectDeclaredMethods() {
  const source = readFileSync(join(root, SDK_DTS), 'utf8');
  const methods = new Set();
  for (const match of source.matchAll(DTS_PATTERN)) methods.add(match[1]);
  return methods;
}

function main() {
  const { methods: hostMethods, params: hostParams, error } = collectHostMethods();
  const declaredMethods = collectDeclaredMethods();
  const sdkParams = collectSdkParams();
  const problems = [];
  if (error) problems.push(error);
  if (hostMethods.size === 0) problems.push(`未从 ${HOST_KT} 解析到任何方法，正则可能已失效`);
  if (declaredMethods.size === 0) problems.push(`未从 ${SDK_DTS} 解析到任何 HostMethodMap 键，正则可能已失效`);

  const processOnlyMethods = new Set([...hostMethods].filter((method) => method !== 'host.log.write'));
  const missingInSdk = [...processOnlyMethods].filter((m) => !declaredMethods.has(m)).sort();
  const missingInHost = [...declaredMethods].filter((m) => !hostMethods.has(m)).sort();
  if (missingInSdk.length > 0) {
    problems.push(`宿主已实现但 SDK 未声明：\n${missingInSdk.map((m) => `  - ${m}`).join('\n')}`);
  }
  if (missingInHost.length > 0) {
    problems.push(`SDK 声明但宿主没有对应分支：\n${missingInHost.map((m) => `  - ${m}`).join('\n')}`);
  }

  let fieldChecked = 0;
  for (const [method, entry] of hostParams) {
    if (entry.passthrough || entry.fields.size === 0) continue;
    const declared = sdkParams.get(method);
    if (!declared) continue;
    fieldChecked += 1;
    const undeclared = [...entry.fields].filter((field) => !declared.has(field)).sort();
    if (undeclared.length) {
      problems.push(`${SDK_DTS} 的 ${method} params 缺少宿主读取的字段：${undeclared.join(', ')}`);
    }
  }

  if (problems.length > 0) {
    console.error(`插件 host 方法表不一致（${relative(root, join(root, SDK_DTS))}）：\n`);
    for (const problem of problems) console.error(`\n${problem}`);
    process.exit(1);
  }
  console.log(`插件 host 方法表一致：宿主 ${processOnlyMethods.size} 个方法，SDK 声明 ${declaredMethods.size} 个；字段级对账覆盖 ${fieldChecked} 个方法`);
}

main();
