'use strict';

// create-aicode-plugin 脚手架的离线自测：在临时目录里以非交互方式从包内模板生成项目，
// 断言标识替换、配置页开关与失败路径都符合预期。不需要网络。
const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');

const root = path.join(__dirname, '..');
const scaffoldDir = path.join(root, 'plugins', 'create-aicode-plugin');
const scaffold = path.join(scaffoldDir, 'index.mjs');

function run(args, cwd) {
  return spawnSync(process.execPath, [scaffold, ...args], { cwd, encoding: 'utf8' });
}

function workspace(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'create-aicode-plugin-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function readJson(file) {
  return JSON.parse(fs.readFileSync(file, 'utf8'));
}

test('默认参数生成完整项目并替换示例标识', (t) => {
  const cwd = workspace(t);
  const result = run(['my-plugin', '--yes'], cwd);
  assert.equal(result.status, 0, result.stderr);

  const project = path.join(cwd, 'my-plugin');
  const manifest = readJson(path.join(project, 'plugin.json'));
  assert.equal(manifest.id, 'example.my-plugin');
  assert.equal(manifest.name.default, 'My Plugin');
  assert.equal(manifest.name['zh-CN'], 'My Plugin');
  assert.ok(manifest.contributes.configPage);
  assert.ok(manifest.contributes.tools.length > 0);
  assert.match(manifest.$schema, /^https:\/\/raw\.githubusercontent\.com\/jieapi\/AiCode\/main\/plugins\/schema\/plugin\.schema\.json$/);

  assert.equal(readJson(path.join(project, 'package.json')).name, 'aicode-plugin-my-plugin');
  for (const file of ['src/index.ts', 'src/pages/config.vue', 'src/pages/config.html', 'build.mjs', 'build-pages.mjs']) {
    assert.ok(fs.existsSync(path.join(project, file)), `缺少 ${file}`);
  }
  const sources = ['src/index.ts', 'src/pages/config.vue', 'src/pages/config.html', 'plugin.json']
    .map((file) => fs.readFileSync(path.join(project, file), 'utf8'))
    .join('\n');
  assert.ok(!sources.includes('example.hello'));
  assert.ok(!sources.includes('Hello 插件'));
  assert.ok(!sources.includes('问好插件'));
});

test('--no-pages 去掉配置页并保留工具骨架', (t) => {
  const cwd = workspace(t);
  const result = run(['demo', '--id', 'dev.demo', '--name', 'Demo', '--name-zh', '演示', '--no-pages', '--yes'], cwd);
  assert.equal(result.status, 0, result.stderr);

  const project = path.join(cwd, 'demo');
  const manifest = readJson(path.join(project, 'plugin.json'));
  assert.equal(manifest.id, 'dev.demo');
  assert.equal(manifest.publisher, 'dev');
  assert.equal(manifest.name.default, 'Demo');
  assert.equal(manifest.name['zh-CN'], '演示');
  assert.equal(manifest.contributes.configPage, undefined);
  assert.ok(manifest.contributes.tools.length > 0);
  assert.ok(!fs.existsSync(path.join(project, 'src', 'pages')));
  assert.ok(fs.existsSync(path.join(project, 'src', 'handlers', 'tools.ts')));
});

test('目录不为空或插件 ID 不合法时失败并说明原因', (t) => {
  const cwd = workspace(t);
  fs.mkdirSync(path.join(cwd, 'taken'));
  fs.writeFileSync(path.join(cwd, 'taken', 'keep.txt'), 'x');
  const occupied = run(['taken', '--yes'], cwd);
  assert.notEqual(occupied.status, 0);
  assert.match(occupied.stderr, /不为空/);

  const invalid = run(['bad', '--id', 'Bad_ID', '--yes'], cwd);
  assert.notEqual(invalid.status, 0);
  assert.match(invalid.stderr, /插件 ID 不合法/);
});

test('--help 输出用法且不生成文件', (t) => {
  const cwd = workspace(t);
  const result = run(['--help'], cwd);
  assert.equal(result.status, 0, result.stderr);
  assert.match(result.stdout, /npm create aicode-plugin@latest/);
  assert.deepEqual(fs.readdirSync(cwd), []);
});
