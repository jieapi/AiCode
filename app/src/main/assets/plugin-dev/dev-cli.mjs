#!/usr/bin/env node
// AiCode 插件本地调试 CLI：由 App 释放到 ~/.aicode/lib/plugin-dev/dev-cli.mjs，
// 通过 ~/.aicode/run/plugin-dev-bridge.json 连接宿主在开发者侧载模式下开放的本地调试桥。
// 单文件无依赖，Node 18+ 可直接运行。源码位于仓库同路径（app/src/main/assets/plugin-dev/dev-cli.mjs）。
import { existsSync, readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import * as path from 'node:path';
import process from 'node:process';

const VERSION = '0.1.0';
const METHOD_ALIASES = {
  tool: 'tool.invoke',
  hook: 'hook.invoke',
  ui: 'ui.invoke',
  dashboard: 'dashboard.invoke',
  backend: 'backend.invoke',
  workflow: 'workflow.invoke',
  sessions: 'sessions.invoke'
};
const BOOLEAN_FLAGS = new Set(['follow', 'help']);

// ---------- 调试桥发现与请求 ----------

function bridgeFilePath() {
  return process.env.AICODE_DEV_BRIDGE_FILE || path.join(homedir(), '.aicode', 'run', 'plugin-dev-bridge.json');
}

function loadBridge() {
  const file = bridgeFilePath();
  let text;
  try {
    text = readFileSync(file, 'utf8');
  } catch {
    throw new Error(
      `未找到调试桥发现文件 ${file}：请确认 App 已开启「开发者侧载」并处于本地模式（远程 SSH 模式不支持调试桥），且至少完成一次启动`
    );
  }
  let data;
  try {
    data = JSON.parse(text);
  } catch {
    throw new Error(`调试桥发现文件不是合法 JSON: ${file}`);
  }
  if (!data || !data.port || !data.token) {
    throw new Error(`调试桥发现文件缺少 port/token: ${file}`);
  }
  return data;
}

function formatNetworkError(error, url) {
  if (error && error.name === 'AbortError') return `调试桥请求超时: ${url}`;
  return `无法连接调试桥 ${url}：${error && error.message ? error.message : error}`;
}

async function request(method, pathname, options = {}) {
  const discovery = loadBridge();
  const url = new URL(`http://127.0.0.1:${discovery.port}${pathname}`);
  for (const [key, value] of Object.entries(options.query || {})) {
    if (value !== undefined && value !== null) url.searchParams.set(key, String(value));
  }
  const controller = new AbortController();
  const timeoutMs = options.timeoutMs || 15_000;
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  let response;
  try {
    response = await fetch(url, {
      method,
      headers: {
        'X-Aicode-Dev-Token': discovery.token,
        ...(options.body === undefined ? {} : { 'Content-Type': 'application/json' })
      },
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: controller.signal
    });
  } catch (error) {
    throw new Error(formatNetworkError(error, url.toString()));
  } finally {
    clearTimeout(timer);
  }
  const text = await response.text();
  let payload;
  try {
    payload = JSON.parse(text);
  } catch {
    throw new Error(`调试桥返回了非 JSON 响应（HTTP ${response.status}）：${text.slice(0, 240)}`);
  }
  return { status: response.status, payload };
}

// ---------- fixture 运行器 ----------

/** 期望值是实际值的子集：对象只比较出现的键，数组要求等长并逐项递归比较。 */
function matchesSubset(actual, expected) {
  if (Array.isArray(expected)) {
    if (!Array.isArray(actual) || actual.length !== expected.length) return false;
    return expected.every((item, index) => matchesSubset(actual[index], item));
  }
  if (expected !== null && typeof expected === 'object') {
    if (actual === null || typeof actual !== 'object' || Array.isArray(actual)) return false;
    return Object.keys(expected).every(
      (key) => Object.prototype.hasOwnProperty.call(actual, key) && matchesSubset(actual[key], expected[key])
    );
  }
  return Object.is(actual, expected);
}

function formatBridgeError(payload) {
  const error = payload && payload.error;
  if (!error) return 'unknown error';
  return `${error.code || 'ERROR'}: ${error.message || ''}`;
}

async function runInvokeCase(item, fixture, plugin, call) {
  if (!item.handler) throw new Error('fixture case 缺少 handler');
  const body = {
    plugin,
    method: item.method || 'tool.invoke',
    handler: item.handler,
    args: item.args || {}
  };
  const hostMocks = { ...(fixture.hostMocks || {}), ...(item.hostMocks || {}) };
  if (Object.keys(hostMocks).length > 0) body.hostMocks = hostMocks;
  if (item.timeoutMs !== undefined) body.timeoutMs = item.timeoutMs;
  const { payload } = await call('POST', '/invoke', {
    body,
    timeoutMs: (item.timeoutMs || 120_000) + 10_000
  });
  if (item.expectError !== undefined) {
    if (payload.ok) {
      throw new Error(`期望失败，但调用成功: ${JSON.stringify(payload.result)}`);
    }
    const expected = item.expectError;
    if (typeof expected === 'string') {
      if (payload.error?.code !== expected) {
        throw new Error(`错误码不匹配: expected ${expected}, got ${payload.error?.code}`);
      }
    } else if (expected && typeof expected === 'object') {
      if (expected.code && payload.error?.code !== expected.code) {
        throw new Error(`错误码不匹配: expected ${expected.code}, got ${payload.error?.code}`);
      }
      if (expected.messageIncludes && !String(payload.error?.message || '').includes(expected.messageIncludes)) {
        throw new Error(
          `错误信息不包含 "${expected.messageIncludes}": ${payload.error?.message || ''}`
        );
      }
    }
    return;
  }
  if (!payload.ok) throw new Error(`调用失败: ${formatBridgeError(payload)}`);
  if (Object.prototype.hasOwnProperty.call(item, 'expectResult')) {
    if (!matchesSubset(payload.result, item.expectResult)) {
      throw new Error(
        `result 不匹配: expected ${JSON.stringify(item.expectResult)}, got ${JSON.stringify(payload.result)}`
      );
    }
  }
}

async function runPageCase(item, plugin, call) {
  if (item.open !== undefined) {
    const body = { plugin };
    if (item.open !== null && item.open !== '' && item.open !== true) body.page = item.open;
    const { payload } = await call('POST', '/page/open', { body, timeoutMs: 30_000 });
    if (!payload.ok) throw new Error(`page.open 失败: ${formatBridgeError(payload)}`);
  }
  if (item.eval !== undefined) {
    const body = { plugin, js: item.eval };
    if (item.timeoutMs !== undefined) body.timeoutMs = item.timeoutMs;
    const { payload } = await call('POST', '/page/eval', {
      body,
      timeoutMs: (item.timeoutMs || 60_000) + 10_000
    });
    if (!payload.ok) throw new Error(`page.eval 失败: ${formatBridgeError(payload)}`);
    if (Object.prototype.hasOwnProperty.call(item, 'expectValue')) {
      if (!matchesSubset(payload.value, item.expectValue)) {
        throw new Error(
          `value 不匹配: expected ${JSON.stringify(item.expectValue)}, got ${JSON.stringify(payload.value)}`
        );
      }
    }
  }
}

/**
 * 运行一份 fixture：cases 里既有 handler 调用，也有页面 open/eval 流程。
 * 返回 { cases: [{ name, ok, message? }] }，不在这里打印或退出。
 */
async function runFixture(fixture, { plugin, call = request } = {}) {
  if (!fixture || !Array.isArray(fixture.cases)) {
    throw new Error('fixture 文件必须包含 cases 数组');
  }
  const results = [];
  for (let index = 0; index < fixture.cases.length; index += 1) {
    const item = fixture.cases[index];
    const name = item.name || item.handler || (item.eval ? 'eval' : `case-${index + 1}`);
    const pluginRef = item.plugin || plugin;
    try {
      if (!pluginRef) throw new Error('fixture 缺少 plugin（可在文件顶层或 case 中指定）');
      if (item.open !== undefined || item.eval !== undefined) {
        await runPageCase(item, pluginRef, call);
      } else {
        await runInvokeCase(item, fixture, pluginRef, call);
      }
      results.push({ name, ok: true });
    } catch (error) {
      results.push({ name, ok: false, message: error && error.message ? error.message : String(error) });
    }
  }
  return { cases: results };
}

// ---------- CLI ----------

function printHelp() {
  console.log(`aicode-plugin-dev ${VERSION} — AiCode 插件本地调试 CLI

用法:
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs status
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs invoke <handler> [--method tool.invoke]
      [--args '<json>' | --args-file <file>] [--timeout <ms>] [--host-mocks <file>]
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs logs [--since <seq>] [--limit <n>] [-f]
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs reload
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs page open [page]
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs page eval <js...>
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs page snapshot [--mode html|text|screenshot]
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs page close
  node ~/.aicode/lib/plugin-dev/dev-cli.mjs test <fixture.json> [...]

选项:
  --project <dirName|id>  指定开发项目目录名或插件 ID；默认读取当前目录 plugin.json 的 id
  -f, --follow            持续输出新增日志
  -h, --help              显示帮助

前置条件:
  App 开启「设置 → 插件 → 开发者侧载」并启用对应开发项目；调试桥发现文件位于
  ~/.aicode/run/plugin-dev-bridge.json（仅本地模式可用）。`);
}

function parseArgs(argv) {
  const positional = [];
  const options = {};
  for (let index = 0; index < argv.length; index += 1) {
    const arg = argv[index];
    if (arg === '--') {
      positional.push(...argv.slice(index + 1));
      break;
    }
    if (arg === '-h' || arg === '--help') {
      options.help = true;
      continue;
    }
    if (arg === '-f' || arg === '--follow') {
      options.follow = true;
      continue;
    }
    if (arg.startsWith('--')) {
      const eq = arg.indexOf('=');
      const name = eq >= 0 ? arg.slice(2, eq) : arg.slice(2);
      if (!name) throw new Error(`无效选项: ${arg}`);
      if (BOOLEAN_FLAGS.has(name)) {
        options[name] = true;
        continue;
      }
      const value = eq >= 0 ? arg.slice(eq + 1) : argv[(index += 1)];
      if (value === undefined) throw new Error(`选项 --${name} 缺少参数值`);
      options[name] = value;
      continue;
    }
    positional.push(arg);
  }
  return { positional, options };
}

function readCwdPluginId() {
  const manifest = path.join(process.cwd(), 'plugin.json');
  if (!existsSync(manifest)) return null;
  try {
    const parsed = JSON.parse(readFileSync(manifest, 'utf8'));
    return typeof parsed.id === 'string' && parsed.id ? parsed.id : null;
  } catch {
    return null;
  }
}

function resolvePlugin(options) {
  if (options.project) return options.project;
  const id = readCwdPluginId();
  if (id) return id;
  throw new Error('当前目录没有可用的 plugin.json，请用 --project 指定开发项目目录名或插件 ID');
}

function parseJson(text, label) {
  try {
    return JSON.parse(text);
  } catch {
    throw new Error(`${label} 不是合法 JSON`);
  }
}

function parseJsonFile(file, label) {
  if (!existsSync(file)) throw new Error(`${label} 文件不存在: ${file}`);
  return parseJson(readFileSync(file, 'utf8'), label);
}

function normalizeMethod(value) {
  const method = String(value || 'tool.invoke').trim();
  return METHOD_ALIASES[method] || method;
}

function parsePositiveInt(value, label) {
  const number = Number(value);
  if (!Number.isFinite(number) || number <= 0) throw new Error(`${label} 必须是正整数`);
  return Math.trunc(number);
}

function printPayload(payload) {
  console.log(JSON.stringify(payload, null, 2));
  if (payload && payload.ok === false) process.exitCode = 1;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function commandStatus() {
  const { payload } = await request('GET', '/status', { timeoutMs: 15_000 });
  printPayload(payload);
}

async function commandInvoke(handler, options) {
  if (!handler) {
    throw new Error('用法: invoke <handler> [--method tool.invoke] [--args <json>]');
  }
  const method = normalizeMethod(options.method);
  let args = {};
  if (options['args-file'] !== undefined) {
    args = parseJsonFile(options['args-file'], '--args-file');
  } else if (options.args !== undefined) {
    args = parseJson(options.args, '--args');
  }
  let hostMocks;
  if (options['host-mocks'] !== undefined) {
    hostMocks = parseJsonFile(options['host-mocks'], '--host-mocks');
  }
  const body = { plugin: resolvePlugin(options), method, handler, args };
  const timeoutMs = options.timeout !== undefined ? parsePositiveInt(options.timeout, '--timeout') : undefined;
  if (timeoutMs !== undefined) body.timeoutMs = timeoutMs;
  if (hostMocks !== undefined) body.hostMocks = hostMocks;
  const { payload } = await request('POST', '/invoke', {
    body,
    timeoutMs: (timeoutMs || 120_000) + 10_000
  });
  printPayload(payload);
}

async function commandLogs(options) {
  const plugin = resolvePlugin(options);
  const since = options.since !== undefined ? Number(options.since) : 0;
  const limit = options.limit !== undefined ? parsePositiveInt(options.limit, '--limit') : 200;
  if (!options.follow) {
    const { payload } = await request('GET', '/logs', {
      query: { plugin, since: Number.isFinite(since) ? since : 0, limit }
    });
    printPayload(payload);
    return;
  }
  let cursor = Number.isFinite(since) ? since : 0;
  for (;;) {
    const { payload } = await request('GET', '/logs', {
      query: { plugin, since: cursor, limit },
      timeoutMs: 15_000
    });
    if (payload.ok === false) {
      printPayload(payload);
      return;
    }
    for (const entry of payload.entries || []) {
      console.log(`[${entry.seq}] ${entry.level} ${entry.message}`);
    }
    cursor = payload.nextSeq ?? cursor;
    await sleep(500);
  }
}

async function commandReload(options) {
  const { payload } = await request('POST', '/reload', {
    body: { plugin: resolvePlugin(options) },
    timeoutMs: 15 * 60_000
  });
  printPayload(payload);
}

async function commandPage(rest, options) {
  const subcommand = rest[0];
  const plugin = resolvePlugin(options);
  if (subcommand === 'open') {
    const page = rest[1];
    const body = { plugin };
    if (page !== undefined) body.page = page;
    const { payload } = await request('POST', '/page/open', { body, timeoutMs: 30_000 });
    printPayload(payload);
    return;
  }
  if (subcommand === 'eval') {
    const js = rest.slice(1).join(' ');
    if (!js) throw new Error('用法: page eval <js...>');
    const body = { plugin, js };
    const timeoutMs = options.timeout !== undefined ? parsePositiveInt(options.timeout, '--timeout') : undefined;
    if (timeoutMs !== undefined) body.timeoutMs = timeoutMs;
    const { payload } = await request('POST', '/page/eval', {
      body,
      timeoutMs: (timeoutMs || 60_000) + 10_000
    });
    printPayload(payload);
    return;
  }
  if (subcommand === 'snapshot') {
    const mode = options.mode || 'text';
    const { payload } = await request('POST', '/page/snapshot', {
      body: { plugin, mode },
      timeoutMs: 40_000
    });
    printPayload(payload);
    return;
  }
  if (subcommand === 'close') {
    const { payload } = await request('POST', '/page/close', { body: { plugin } });
    printPayload(payload);
    return;
  }
  throw new Error('用法: page open|eval|snapshot|close');
}

async function commandTest(files, options) {
  if (files.length === 0) {
    throw new Error('用法: test <fixture.json> [...]');
  }
  let passed = 0;
  let failed = 0;
  for (const file of files) {
    const fixture = parseJsonFile(file, 'fixture');
    let plugin = options.project || fixture.plugin;
    if (!plugin) {
      const id = readCwdPluginId();
      if (!id) throw new Error(`${file} 未指定 plugin，且当前目录没有 plugin.json`);
      plugin = id;
    }
    const report = await runFixture(fixture, { plugin, call: request });
    for (const item of report.cases) {
      if (item.ok) {
        passed += 1;
        console.log(`PASS ${item.name}`);
      } else {
        failed += 1;
        console.log(`FAIL ${item.name}: ${item.message}`);
      }
    }
  }
  console.log(`\n${passed} passed, ${failed} failed`);
  if (failed > 0) process.exitCode = 1;
}

async function main() {
  const { positional, options } = parseArgs(process.argv.slice(2));
  if (options.help || positional.length === 0) {
    printHelp();
    return;
  }
  const [command, ...rest] = positional;
  switch (command) {
    case 'status':
      await commandStatus();
      break;
    case 'invoke':
      await commandInvoke(rest[0], options);
      break;
    case 'logs':
      await commandLogs(options);
      break;
    case 'reload':
      await commandReload(options);
      break;
    case 'page':
      await commandPage(rest, options);
      break;
    case 'test':
      await commandTest(rest, options);
      break;
    default:
      throw new Error(`未知命令: ${command}（使用 --help 查看用法）`);
  }
}

main().catch((error) => {
  console.error(error && error.message ? error.message : String(error));
  process.exit(1);
});
