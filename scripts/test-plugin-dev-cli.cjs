'use strict';

// aicode-plugin-dev CLI 的离线自测：起一个假调试桥 HTTP 服务，验证发现文件、鉴权头、
// 各命令的请求体、退出码与 fixture 用例匹配逻辑；不需要真机。
// 假服务与 CLI 子进程在同一进程里跑，必须用异步 spawn，不能 spawnSync 阻塞事件循环。
const assert = require('node:assert/strict');
const { spawn, spawnSync } = require('node:child_process');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');

const root = path.join(__dirname, '..');
const cli = path.join(root, 'app', 'src', 'main', 'assets', 'plugin-dev', 'dev-cli.mjs');
const TOKEN = 'test-token';

function startBridge(t) {
  const requests = [];
  const server = http.createServer((req, res) => {
    let raw = '';
    req.on('data', (chunk) => {
      raw += chunk;
    });
    req.on('end', () => {
      const body = raw ? JSON.parse(raw) : undefined;
      requests.push({
        method: req.method,
        url: req.url,
        token: req.headers['x-aicode-dev-token'],
        body
      });
      if (req.headers['x-aicode-dev-token'] !== TOKEN) {
        res.writeHead(401, { 'Content-Type': 'application/json' });
        res.end(JSON.stringify({ ok: false, error: { code: 'UNAUTHORIZED', message: 'bad token' } }));
        return;
      }
      const url = new URL(req.url, 'http://127.0.0.1');
      let payload;
      if (url.pathname === '/status') {
        payload = { ok: true, projects: [{ dirName: 'demo', manifestId: 'demo.hello', pluginId: 'dev-demo.hello' }] };
      } else if (url.pathname === '/invoke') {
        if (body.handler === 'tools.fail') {
          payload = { ok: false, error: { code: 'PLUGIN_ERROR', message: 'boom' } };
        } else if (body.handler === 'tools.mocked') {
          payload = { ok: true, result: { mocked: body.hostMocks || {} } };
        } else {
          payload = { ok: true, result: { echo: body.args, method: body.method } };
        }
      } else if (url.pathname === '/logs') {
        const since = Number(url.searchParams.get('since') || 0);
        payload = {
          ok: true,
          pluginId: 'dev-demo.hello',
          entries: [{ seq: since + 1, time: 1, level: 'info', message: 'hello' }],
          nextSeq: since + 1
        };
      } else if (url.pathname === '/reload') {
        payload = { ok: true };
      } else if (url.pathname === '/page/open') {
        payload = { ok: true, page: body.page || 'config', url: 'http://127.0.0.1:5173/index.html' };
      } else if (url.pathname === '/page/eval') {
        payload = { ok: true, value: 'title:demo' };
      } else if (url.pathname === '/page/snapshot') {
        payload = { ok: true, mode: body.mode, content: 'text' };
      } else {
        payload = { ok: false, error: { code: 'NOT_FOUND', message: url.pathname } };
      }
      res.writeHead(200, { 'Content-Type': 'application/json' });
      res.end(JSON.stringify(payload));
    });
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      t.after(() => {
        server.closeAllConnections?.();
        server.close();
      });
      resolve({ server, port: server.address().port, requests });
    });
  });
}

function workspace(t, port, withManifest = true) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'aicode-plugin-dev-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  if (withManifest) {
    fs.writeFileSync(
      path.join(dir, 'plugin.json'),
      JSON.stringify({ id: 'demo.hello', runtime: { type: 'javascript', entry: 'dist/main.js' } })
    );
  }
  const bridgeFile = path.join(dir, 'plugin-dev-bridge.json');
  fs.writeFileSync(
    bridgeFile,
    JSON.stringify({ version: 1, host: '127.0.0.1', port, token: TOKEN })
  );
  return { dir, bridgeFile };
}

function runCli(cwd, bridgeFile, args) {
  return new Promise((resolve, reject) => {
    const child = spawn(process.execPath, [cli, ...args], {
      cwd,
      env: { ...process.env, AICODE_DEV_BRIDGE_FILE: bridgeFile }
    });
    let stdout = '';
    let stderr = '';
    child.stdout.setEncoding('utf8');
    child.stderr.setEncoding('utf8');
    child.stdout.on('data', (chunk) => {
      stdout += chunk;
    });
    child.stderr.on('data', (chunk) => {
      stderr += chunk;
    });
    child.on('error', reject);
    child.on('close', (status) => resolve({ status, stdout, stderr }));
  });
}

test('help 输出用法并成功退出', () => {
  const result = spawnSync(process.execPath, [cli, '--help'], { encoding: 'utf8' });
  assert.equal(result.status, 0);
  assert.match(result.stdout, /aicode-plugin-dev/);
  assert.match(result.stdout, /page eval/);
});

test('status 带 token 调用 /status 并输出 JSON', async (t) => {
  const bridge = await startBridge(t);
  const { dir, bridgeFile } = workspace(t, bridge.port);
  const result = await runCli(dir, bridgeFile, ['status']);
  assert.equal(result.status, 0, result.stderr);
  const payload = JSON.parse(result.stdout);
  assert.equal(payload.ok, true);
  assert.equal(payload.projects[0].pluginId, 'dev-demo.hello');
  assert.equal(bridge.requests[0].token, TOKEN);
  assert.equal(bridge.requests[0].method, 'GET');
});

test('invoke 发送 method/handler/args 并输出结果', async (t) => {
  const bridge = await startBridge(t);
  const { dir, bridgeFile } = workspace(t, bridge.port);
  const result = await runCli(dir, bridgeFile, [
    'invoke',
    'tools.echo',
    '--method',
    'hook',
    '--args',
    '{"text":"hi"}'
  ]);
  assert.equal(result.status, 0, result.stderr);
  const request = bridge.requests.at(-1);
  assert.equal(request.url, '/invoke');
  assert.deepEqual(request.body, {
    plugin: 'demo.hello',
    method: 'hook.invoke',
    handler: 'tools.echo',
    args: { text: 'hi' }
  });
  const payload = JSON.parse(result.stdout);
  assert.deepEqual(payload.result, { echo: { text: 'hi' }, method: 'hook.invoke' });
});

test('invoke 失败时输出 ok=false 并以 1 退出', async (t) => {
  const bridge = await startBridge(t);
  const { dir, bridgeFile } = workspace(t, bridge.port);
  const result = await runCli(dir, bridgeFile, ['invoke', 'tools.fail']);
  assert.equal(result.status, 1);
  const payload = JSON.parse(result.stdout);
  assert.equal(payload.ok, false);
  assert.equal(payload.error.code, 'PLUGIN_ERROR');
});

test('logs 传递 since/limit 查询参数', async (t) => {
  const bridge = await startBridge(t);
  const { dir, bridgeFile } = workspace(t, bridge.port);
  const result = await runCli(dir, bridgeFile, ['logs', '--since', '5', '--limit', '10']);
  assert.equal(result.status, 0, result.stderr);
  const request = bridge.requests.at(-1);
  assert.match(request.url, /^\/logs\?/);
  const query = new URL(request.url, 'http://127.0.0.1').searchParams;
  assert.equal(query.get('plugin'), 'demo.hello');
  assert.equal(query.get('since'), '5');
  assert.equal(query.get('limit'), '10');
  const payload = JSON.parse(result.stdout);
  assert.equal(payload.entries[0].seq, 6);
});

test('reload 与 page 命令走对应接口', async (t) => {
  const bridge = await startBridge(t);
  const { dir, bridgeFile } = workspace(t, bridge.port);

  const reload = await runCli(dir, bridgeFile, ['reload']);
  assert.equal(reload.status, 0, reload.stderr);
  assert.equal(bridge.requests.at(-1).url, '/reload');

  const open = await runCli(dir, bridgeFile, ['page', 'open', 'config']);
  assert.equal(open.status, 0, open.stderr);
  assert.deepEqual(bridge.requests.at(-1).body, { plugin: 'demo.hello', page: 'config' });

  const evalResult = await runCli(dir, bridgeFile, ['page', 'eval', 'return document.title']);
  assert.equal(evalResult.status, 0, evalResult.stderr);
  assert.equal(bridge.requests.at(-1).body.js, 'return document.title');
  assert.equal(JSON.parse(evalResult.stdout).value, 'title:demo');

  const snapshot = await runCli(dir, bridgeFile, ['page', 'snapshot', '--mode', 'text']);
  assert.equal(snapshot.status, 0, snapshot.stderr);
  assert.deepEqual(bridge.requests.at(-1).body, { plugin: 'demo.hello', mode: 'text' });
});

test('fixture 用例按期望结果与错误码逐条报告', async (t) => {
  const bridge = await startBridge(t);
  const { dir, bridgeFile } = workspace(t, bridge.port);
  const fixtureFile = path.join(dir, 'fixture.json');
  fs.writeFileSync(
    fixtureFile,
    JSON.stringify({
      cases: [
        {
          name: 'echo ok',
          handler: 'tools.echo',
          args: { text: 'hi' },
          expectResult: { echo: { text: 'hi' }, method: 'tool.invoke' }
        },
        {
          name: 'mocked host api',
          handler: 'tools.mocked',
          hostMocks: { 'host.notify': { result: { ok: true } } },
          expectResult: { mocked: { 'host.notify': { result: { ok: true } } } }
        },
        { name: 'expected failure', handler: 'tools.fail', expectError: 'PLUGIN_ERROR' },
        { name: 'ui title', open: 'config', eval: 'return document.title', expectValue: 'title:demo' }
      ]
    })
  );
  const result = await runCli(dir, bridgeFile, ['test', fixtureFile]);
  assert.equal(result.status, 0, result.stdout + result.stderr);
  assert.match(result.stdout, /PASS echo ok/);
  assert.match(result.stdout, /4 passed, 0 failed/);
});

test('fixture 不满足时报告 FAIL 并以 1 退出', async (t) => {
  const bridge = await startBridge(t);
  const { dir, bridgeFile } = workspace(t, bridge.port);
  const fixtureFile = path.join(dir, 'fixture.json');
  fs.writeFileSync(
    fixtureFile,
    JSON.stringify({
      cases: [
        {
          name: 'wrong expectation',
          handler: 'tools.echo',
          args: { text: 'hi' },
          expectResult: { echo: { text: 'bye' } }
        }
      ]
    })
  );
  const result = await runCli(dir, bridgeFile, ['test', fixtureFile]);
  assert.equal(result.status, 1);
  assert.match(result.stdout, /FAIL wrong expectation/);
  assert.match(result.stdout, /0 passed, 1 failed/);
});

test('缺少发现文件时给出明确提示', async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'aicode-plugin-dev-missing-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const result = await runCli(dir, path.join(dir, 'missing.json'), ['status']);
  assert.equal(result.status, 1);
  assert.match(result.stderr, /调试桥发现文件/);
});
