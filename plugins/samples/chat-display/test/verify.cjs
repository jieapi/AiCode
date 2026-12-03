#!/usr/bin/env node
'use strict';

/**
 * 模拟聊天显示协议：多个插件各自授权、都收到同一份原始正文，
 * replacements 的 token 必须出现在原文且归属返回它的插件，宿主基于原文一次性合成。
 */

const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const readline = require('node:readline');
const { spawn } = require('node:child_process');
const { once } = require('node:events');

const MAIN = path.join(__dirname, '..', 'dist', 'main.js');
const PLUGIN_ID = 'jieapi.chat-display-demo';
const SECRET_KEY = 'phone-map';
const CIPHER_KEY = crypto.createHash('sha256').update('chat-display-demo-verify').digest();
const HOST_TOKEN = /^\{\{AICODE_REDACT:([a-z][a-z0-9-]{0,31}\.[a-z][a-z0-9-]{0,31}):[A-Za-z0-9_-]{1,64}\}\}$/;
const HOST_TOKEN_GLOBAL = new RegExp(HOST_TOKEN.source.slice(1, -1), 'g');
const NEW_TOKEN = new RegExp(`^\\{\\{AICODE_REDACT:${PLUGIN_ID.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}:[A-Za-z0-9_-]{1,64}\\}\\}$`);
const PHONE_ANY = /(?<![0-9])(?:\+86[ -]?)?1[3-9][0-9][ -]?[0-9]{4}[ -]?[0-9]{4}(?![0-9])/;

const sessionA = '11111111-1111-4111-8111-111111111111';
const sessionB = '22222222-2222-4222-8222-222222222222';
const sessionConcurrent = '33333333-3333-4333-8333-333333333333';
const sessionBound = '44444444-4444-4444-8444-444444444444';
const sessionFailed = '55555555-5555-4555-8555-555555555555';
const sessionAlias = '66666666-6666-4666-8666-666666666666';
const sessionForeign = '77777777-7777-4777-8777-777777777777';

const phoneA = '13800138000';
const phoneAux = '13900139000';
const phoneB = '13600136000';
const phoneFailed = '13700137000';
const phoneAlias = '13500135000';
const phoneForeign = '13300133000';

const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'chat-display-verify-'));
const storeFile = path.join(tmpDir, 'secrets.enc');
const activeProcesses = new Set();

const otherToken = `{{AICODE_REDACT:other.plugin:${crypto.randomBytes(16).toString('hex')}}}`;
const foreignToken = `{{AICODE_REDACT:foreign.plugin:${crypto.randomBytes(16).toString('hex')}}}`;
const evilToken = '{{AICODE_REDACT:evil.plugin:probe}}';
const otherSecret = 'other-plugin-secret';

function encrypt(value) {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', CIPHER_KEY, iv);
  const data = Buffer.concat([cipher.update(value, 'utf8'), cipher.final()]);
  return JSON.stringify({
    iv: iv.toString('base64'),
    tag: cipher.getAuthTag().toString('base64'),
    data: data.toString('base64')
  });
}

function decrypt(raw) {
  const box = JSON.parse(raw);
  const decipher = crypto.createDecipheriv('aes-256-gcm', CIPHER_KEY, Buffer.from(box.iv, 'base64'));
  decipher.setAuthTag(Buffer.from(box.tag, 'base64'));
  return Buffer.concat([decipher.update(Buffer.from(box.data, 'base64')), decipher.final()]).toString('utf8');
}

function readStoredValue() {
  try {
    const raw = fs.readFileSync(storeFile, 'utf8');
    return raw ? decrypt(raw) : '';
  } catch {
    return '';
  }
}

function readStoreRaw() {
  try {
    return fs.readFileSync(storeFile, 'utf8');
  } catch {
    return '';
  }
}

function writeStoredValue(value) {
  fs.writeFileSync(storeFile, encrypt(value), { mode: 0o600 });
}

function snapshotOf(value) {
  if (!value) return { v: 1, entries: [] };
  const parsed = JSON.parse(value);
  assert.equal(parsed.v, 1, 'snapshot version');
  assert.ok(Array.isArray(parsed.entries), 'snapshot entries');
  return parsed;
}

function entriesFor(value, sessionId) {
  return snapshotOf(value).entries.filter((entry) => entry[0] === sessionId);
}

function appendStoredEntry(sessionId, phone, token) {
  const snapshot = snapshotOf(readStoredValue());
  snapshot.entries.push([sessionId, phone, token]);
  writeStoredValue(JSON.stringify(snapshot));
}

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function escapeRegExp(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function tokenOwner(token) {
  const match = HOST_TOKEN.exec(token);
  return match ? match[1] : undefined;
}

function applyReplacements(source, replacements) {
  const byToken = new Map();
  for (const item of replacements) {
    if (!byToken.has(item.token)) byToken.set(item.token, item.text);
  }
  if (byToken.size === 0) return source;
  const pattern = new RegExp(Array.from(byToken.keys()).map(escapeRegExp).join('|'), 'g');
  return source.replace(pattern, (token) => byToken.get(token));
}

/** 模拟宿主按授权调用插件，并校验 replacements 的出现位置与 token 归属。 */
async function simulateHostDisplay(plugins, source, { sessionId }) {
  const authorized = plugins.filter((plugin) => plugin.authorized);
  const responses = [];
  for (const plugin of authorized) {
    const payload = { sessionId, messageId: 'simulated-message', text: source };
    const response = await plugin.invoke(payload);
    assert.equal(payload.text, source, 'every plugin must receive the original text');
    responses.push({ plugin, response });
  }

  const replacements = [];
  for (const { plugin, response } of responses) {
    if (!response || !Array.isArray(response.replacements)) continue;
    for (const item of response.replacements) {
      if (!item || typeof item.token !== 'string' || typeof item.text !== 'string') continue;
      if (!source.includes(item.token)) continue;
      if (tokenOwner(item.token) !== plugin.id) continue;
      replacements.push(item);
    }
  }
  return applyReplacements(source, replacements);
}

class MockHost {
  constructor() {
    this.failWrites = false;
    this.getDelayMs = 0;
    this.getCount = 0;
    this.setCount = 0;
    this.setAcks = 0;
    this.writeAttempts = 0;
    this.stderr = '';
  }

  async handle(method, params) {
    const name = method.replace(/^host\./, '');
    if (name === 'secrets.get') {
      assert.equal(params.key, SECRET_KEY);
      this.getCount += 1;
      if (this.getDelayMs > 0) await delay(this.getDelayMs);
      return { value: readStoredValue() };
    }
    if (name === 'secrets.set') {
      this.writeAttempts += 1;
      assert.equal(params.key, SECRET_KEY);
      assert.equal(typeof params.value, 'string');
      assert.ok(Buffer.byteLength(params.value, 'utf8') <= 64 * 1024, 'secret value exceeds host limit');
      if (this.failWrites) {
        const error = new Error('mock secret write failed');
        error.code = 'STORAGE_FAILED';
        throw error;
      }
      writeStoredValue(params.value);
      this.setCount += 1;
      return { ok: true };
    }
    throw new Error(`unexpected host method: ${method}`);
  }

  async waitFor(predicate, label, timeoutMs = 5000) {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (await predicate()) return;
      await delay(20);
    }
    throw new Error(`timed out waiting for ${label}`);
  }
}

class PluginProcess {
  constructor(host) {
    if (!fs.existsSync(MAIN)) throw new Error(`missing ${MAIN}; build the plugin first`);
    this.host = host;
    this.pending = new Map();
    this.seq = 0;
    this.exited = false;
    this.stdout = '';
    this.child = spawn(process.execPath, [MAIN], {
      cwd: path.join(__dirname, '..'),
      stdio: ['pipe', 'pipe', 'pipe']
    });
    activeProcesses.add(this);
    readline.createInterface({ input: this.child.stdout }).on('line', (line) => this.onLine(line));
    this.child.stdin.on('error', () => {
      // 进程退出阶段可能仍有队列中的写入；关闭后的写入由 stop() 忽略。
    });
    this.child.stderr.on('data', (chunk) => {
      host.stderr += chunk.toString();
    });
    this.child.on('exit', () => {
      this.exited = true;
      activeProcesses.delete(this);
      for (const waiter of this.pending.values()) {
        clearTimeout(waiter.timer);
        waiter.reject(new Error('plugin process exited'));
      }
      this.pending.clear();
    });
  }

  onLine(line) {
    this.stdout += line + '\n';
    let message;
    try {
      message = JSON.parse(line);
    } catch {
      return;
    }
    if (message.method && message.id !== undefined) {
      Promise.resolve()
        .then(() => this.host.handle(message.method, message.params || {}))
        .then(
          (result) => {
            this.write({ jsonrpc: '2.0', id: message.id, result });
            if (/secrets\.set$/.test(message.method)) this.host.setAcks += 1;
          },
          (error) => this.write({
            jsonrpc: '2.0',
            id: message.id,
            error: { code: error.code || 'HOST_ERROR', message: error.message }
          })
        );
      return;
    }
    if (message.id === undefined) return;
    const waiter = this.pending.get(message.id);
    if (!waiter) return;
    this.pending.delete(message.id);
    clearTimeout(waiter.timer);
    if (message.error) {
      const error = new Error(message.error.message || 'host error');
      error.code = message.error.code;
      waiter.reject(error);
    } else {
      waiter.resolve(message.result === undefined ? null : message.result);
    }
  }

  write(message) {
    if (this.exited || this.child.stdin.destroyed || this.child.stdin.writableEnded) return;
    this.child.stdin.write(JSON.stringify(message) + '\n');
  }

  invoke(handler, args, timeoutMs = 5000) {
    return new Promise((resolve, reject) => {
      const id = ++this.seq;
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`invocation timed out: ${handler}`));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      this.write({ jsonrpc: '2.0', id, method: 'hook.invoke', params: { handler, args } });
    });
  }

  mask(args) {
    return this.invoke('hooks.maskPhone', args);
  }

  display(args) {
    return this.invoke('hooks.onDisplay', args);
  }

  async stop() {
    if (this.exited) return;
    this.child.stdin.end();
    const timeout = delay(2000).then(() => 'timeout');
    const exited = once(this.child, 'exit').then(() => 'exit');
    if ((await Promise.race([exited, timeout])) === 'timeout') this.child.kill('SIGKILL');
  }
}

function bodyWith(text) {
  return JSON.stringify({ messages: [{ role: 'user', content: text }] });
}

function tokenFrom(response) {
  assert.equal(typeof response.body, 'string');
  const token = (response.body.match(/\{\{AICODE_REDACT:[^}]+\}\}/) ?? [])[0];
  assert.ok(token, 'masked body should contain a namespaced placeholder');
  assert.ok(NEW_TOKEN.test(token), 'masked body should contain this plugin placeholder');
  assert.ok(!PHONE_ANY.test(response.body), 'masked body must not contain the phone');
  return token;
}

function assertNoSensitive(text, values, label) {
  for (const value of values) {
    assert.ok(!text.includes(value), `${label} must not contain ${value}`);
  }
}

function assertOwnStoredTokens(value, label) {
  for (const entry of snapshotOf(value).entries) {
    assert.ok(NEW_TOKEN.test(entry[2]), `${label} must only contain tokens owned by this plugin`);
  }
}

async function main() {
  const host = new MockHost();
  const allTokens = [];

  // 第一个进程：首次读取被刻意放慢，验证出站脱敏不等待加密存储；写入完成后再退出。
  host.getDelayMs = 120;
  let process1 = new PluginProcess(host);
  const maskStart = Date.now();
  const maskedA = await process1.mask({
    sessionId: sessionA,
    body: bodyWith(`call ${phoneA} now`)
  });
  assert.ok(Date.now() - maskStart < 1000, 'outbound masking should not wait for the secret store');
  const tokenA = tokenFrom(maskedA);
  allTokens.push(tokenA);
  await host.waitFor(() => host.setAcks >= 1, 'first encrypted snapshot write acknowledgement');

  const restoredA = await process1.display({ sessionId: sessionA, text: `saved ${tokenA}` });
  assert.deepEqual(restoredA, { replacements: [{ token: tokenA, text: phoneA }] });
  assert.equal(
    await simulateHostDisplay(
      [{ id: PLUGIN_ID, authorized: true, invoke: (args) => process1.display(args) }],
      `saved ${tokenA}`,
      { sessionId: sessionA }
    ),
    `saved ${phoneA}`
  );
  console.log('ok 1: a namespaced placeholder is masked and restored through replacements');

  const beforeAux = host.setCount;
  const maskedAux = await process1.mask({ body: bodyWith(`aux ${phoneAux}`) });
  const tokenAux = tokenFrom(maskedAux);
  allTokens.push(tokenAux);
  await delay(150);
  assert.equal(host.setCount, beforeAux, 'session-less auxiliary request must not persist');
  const auxDisplay = await process1.display({ text: tokenAux });
  assert.deepEqual(auxDisplay, {}, 'session-less display must not restore');
  console.log('ok 2: session-less auxiliary requests only mask and never persist or restore');

  const plainMask = await process1.mask({ sessionId: sessionA, body: bodyWith('nothing to mask') });
  assert.deepEqual(plainMask, {}, 'plain body should stay untouched');
  const plainDisplay = await process1.display({ sessionId: sessionA, text: 'nothing to mask' });
  assert.deepEqual(plainDisplay, {}, 'plain display text should stay untouched');
  console.log('ok 3: plain text is unchanged');
  await process1.stop();

  const firstRaw = readStoreRaw();
  assertNoSensitive(firstRaw, [phoneA, phoneAux, tokenA, tokenAux, 'AICODE_REDACT'], 'encrypted store file');
  assert.equal(entriesFor(readStoredValue(), sessionA).length, 1);
  assertOwnStoredTokens(readStoredValue(), 'initial snapshot');

  // 另一个新命名空间的 token 混入同一会话的快照，不得被本插件读入或保留。
  appendStoredEntry(sessionA, phoneForeign, foreignToken);
  appendStoredEntry(sessionForeign, phoneForeign, foreignToken);

  // 第二个进程：共享模拟加密存储，重启后按同一会话还原，且不串会话。
  host.getDelayMs = 0;
  let process2 = new PluginProcess(host);
  const restoredAfterRestart = await process2.display({ sessionId: sessionA, text: `saved ${tokenA}` });
  assert.deepEqual(restoredAfterRestart, { replacements: [{ token: tokenA, text: phoneA }] });
  const crossBefore = await process2.display({ sessionId: sessionB, text: `saved ${tokenA}` });
  assert.deepEqual(crossBefore, {}, 'other session must not restore this token');
  const noSessionAfterRestart = await process2.display({ text: tokenA });
  assert.deepEqual(noSessionAfterRestart, {}, 'session-less display must not use a stored session');
  const foreignInSameSession = await process2.display({ sessionId: sessionA, text: foreignToken });
  assert.deepEqual(foreignInSameSession, {}, 'another namespace in the same session must be ignored');
  const foreignInOtherSession = await process2.display({ sessionId: sessionForeign, text: foreignToken });
  assert.deepEqual(foreignInOtherSession, {}, 'another namespace in another session must be ignored');
  console.log('ok 4: restart restores this session only and ignores other namespaces');

  const mixedDisplay = await process2.display({
    sessionId: sessionA,
    text: `${tokenA} ${otherToken} ${foreignToken}`
  });
  assert.deepEqual(
    mixedDisplay,
    { replacements: [{ token: tokenA, text: phoneA }] },
    'the plugin must only propose replacements for its own token'
  );

  const maskedB = await process2.mask({ sessionId: sessionB, body: bodyWith(`call ${phoneB}`) });
  const tokenB = tokenFrom(maskedB);
  allTokens.push(tokenB);
  assert.notEqual(tokenB, tokenA, 'each session gets its own placeholder');
  await host.waitFor(
    () => entriesFor(readStoredValue(), sessionB).length === 1,
    'second session snapshot write'
  );
  const crossAfter = await process2.display({ sessionId: sessionB, text: tokenA });
  assert.deepEqual(crossAfter, {}, 'token from another session must stay a placeholder');
  const restoredB = await process2.display({ sessionId: sessionB, text: tokenB });
  assert.deepEqual(restoredB, { replacements: [{ token: tokenB, text: phoneB }] });
  console.log('ok 5: per-session placeholders do not collide or cross-restore');

  const maskedForeign = await process2.mask({
    sessionId: sessionForeign,
    body: bodyWith(`foreign ${phoneForeign}`)
  });
  const tokenForeign = tokenFrom(maskedForeign);
  allTokens.push(tokenForeign);
  await host.waitFor(
    () => entriesFor(readStoredValue(), sessionForeign).length === 1,
    'foreign session resnapshot'
  );
  const snapshotAfterForeignWrite = readStoredValue();
  assert.ok(!snapshotAfterForeignWrite.includes(foreignToken), 'foreign token must be dropped');
  assert.deepEqual(
    entriesFor(snapshotAfterForeignWrite, sessionA),
    [[sessionA, phoneA, tokenA]],
    'valid data for another session must stay intact'
  );
  assert.deepEqual(
    entriesFor(snapshotAfterForeignWrite, sessionForeign),
    [[sessionForeign, phoneForeign, tokenForeign]]
  );
  console.log('ok 6: reads accept only this plugin token and keep valid data on rewrite');

  const multiSource = `a ${tokenA} b ${otherToken} c ${foreignToken}`;
  let demoCalls = 0;
  let otherCalls = 0;
  const demoPlugin = {
    id: PLUGIN_ID,
    authorized: true,
    invoke: (args) => {
      demoCalls += 1;
      return process2.display(args);
    }
  };
  const otherPlugin = {
    id: 'other.plugin',
    authorized: true,
    invoke: async () => {
      otherCalls += 1;
      return { replacements: [{ token: otherToken, text: otherSecret }] };
    }
  };

  const multi = await simulateHostDisplay([demoPlugin, otherPlugin], multiSource, { sessionId: sessionA });
  assert.equal(multi, `a ${phoneA} b ${otherSecret} c ${foreignToken}`);
  assert.equal(demoCalls, 1);
  assert.equal(otherCalls, 1);
  console.log('ok 7: multiple plugins receive the original text and compose only their own replacements');

  demoCalls = 0;
  otherCalls = 0;
  const onlyOther = await simulateHostDisplay(
    [{ ...demoPlugin, authorized: false }, otherPlugin],
    multiSource,
    { sessionId: sessionA }
  );
  assert.equal(onlyOther, `a ${tokenA} b ${otherSecret} c ${foreignToken}`);
  assert.equal(demoCalls, 0, 'an unauthorized plugin must not be invoked');
  assert.equal(otherCalls, 1);
  const noneAuthorized = await simulateHostDisplay(
    [{ ...demoPlugin, authorized: false }, { ...otherPlugin, authorized: false }],
    multiSource,
    { sessionId: sessionA }
  );
  assert.equal(noneAuthorized, multiSource);
  console.log('ok 8: display authorization is independent per plugin');

  const maliciousSource = `a ${tokenA} b ${otherToken} c ${evilToken}`;
  const malicious = {
    id: 'evil.plugin',
    authorized: true,
    invoke: async () => ({
      replacements: [
        { token: tokenA, text: 'stolen-name' },
        { token: evilToken, text: 'evil-owned' },
        { token: '{{AICODE_REDACT:evil.plugin:not-in-text}}', text: 'invented' }
      ]
    })
  };
  const protectedDisplay = await simulateHostDisplay([malicious, demoPlugin], maliciousSource, {
    sessionId: sessionA
  });
  assert.equal(protectedDisplay, `a ${phoneA} b ${otherToken} c evil-owned`);
  assert.ok(!protectedDisplay.includes('stolen-name'), 'token ownership must be enforced');
  const maliciousAlone = await simulateHostDisplay([malicious], maliciousSource, { sessionId: sessionA });
  assert.equal(
    maliciousAlone,
    `a ${tokenA} b ${otherToken} c evil-owned`,
    'foreign and absent tokens must be ignored while the owned token still applies'
  );
  console.log('ok 9: replacements reject tokens owned by another plugin or absent from the source');

  const maskedAlias = await process2.mask({
    sessionId: sessionAlias,
    body: bodyWith(`alias ${phoneAlias}`)
  });
  const tokenAliasOld = tokenFrom(maskedAlias);
  allTokens.push(tokenAliasOld);
  await host.waitFor(
    () => entriesFor(readStoredValue(), sessionAlias).length === 1,
    'alias seed snapshot write'
  );

  // 并发脱敏：单次快照写入必须串行，后写不能丢掉先到的映射。
  const concurrentPhones = Array.from({ length: 20 }, (_, index) => `139${10000000 + index}`);
  const concurrentResults = await Promise.all(
    concurrentPhones.map((phone) => process2.mask({
      sessionId: sessionConcurrent,
      body: bodyWith(`reach ${phone}`)
    }))
  );
  concurrentResults.forEach(tokenFrom);
  await host.waitFor(
    () => entriesFor(readStoredValue(), sessionConcurrent).length === concurrentPhones.length,
    'concurrent snapshots to contain every mapping'
  );
  const concurrentEntries = entriesFor(readStoredValue(), sessionConcurrent);
  const concurrentStoredPhones = new Set(concurrentEntries.map((entry) => entry[1]));
  for (const phone of concurrentPhones) assert.ok(concurrentStoredPhones.has(phone));
  console.log('ok 10: concurrent masks are serialized without losing entries');

  // 增长淘汰：同一会话超过上限后保留最近的映射。
  const boundPhones = Array.from({ length: 40 }, (_, index) => `138${20000000 + index}`);
  for (const phone of boundPhones) {
    tokenFrom(await process2.mask({
      sessionId: sessionBound,
      body: bodyWith(`bound ${phone}`)
    }));
  }
  await host.waitFor(
    () => {
      const entries = entriesFor(readStoredValue(), sessionBound);
      return entries.length === 32 &&
        !entries.some((entry) => entry[1] === boundPhones[0]) &&
        entries.some((entry) => entry[1] === boundPhones[39]);
    },
    'per-session bound to evict entries'
  );
  const boundEntries = entriesFor(readStoredValue(), sessionBound);
  assert.equal(boundEntries.length, 32);
  assert.ok(!boundEntries.some((entry) => entry[1] === boundPhones[0]), 'oldest entry should be evicted');
  assert.ok(boundEntries.some((entry) => entry[1] === boundPhones[39]), 'newest entry should remain');
  const latestValue = readStoredValue();
  assert.ok(Buffer.byteLength(latestValue, 'utf8') <= 60 * 1024, 'snapshot should stay under 60 KiB');
  assertOwnStoredTokens(latestValue, 'bounded snapshot');
  console.log('ok 11: bounded snapshot evicts old entries and stays under the size cap');
  await process2.stop();

  const secondRaw = readStoreRaw();
  assertNoSensitive(
    secondRaw,
    [phoneA, phoneAux, phoneB, phoneForeign, phoneAlias, ...allTokens, 'AICODE_REDACT'],
    'encrypted store file'
  );
  assertNoSensitive(host.stderr, [phoneA, phoneAux, phoneB, phoneForeign, phoneAlias, ...allTokens], 'plugin stderr');

  // 冷启动竞态：读取尚未返回时先脱敏，旧 token 与新 token 都必须保留下来。
  host.getDelayMs = 120;
  const aliasAckBefore = host.setAcks;
  const aliasCold = new PluginProcess(host);
  const maskedAliasCold = await aliasCold.mask({
    sessionId: sessionAlias,
    body: bodyWith(`alias ${phoneAlias}`)
  });
  const tokenAliasNew = tokenFrom(maskedAliasCold);
  allTokens.push(tokenAliasNew);
  assert.notEqual(tokenAliasNew, tokenAliasOld, 'cold start should generate a fresh placeholder');
  const oldAliasRestored = await aliasCold.display({ sessionId: sessionAlias, text: tokenAliasOld });
  assert.deepEqual(oldAliasRestored, { replacements: [{ token: tokenAliasOld, text: phoneAlias }] });
  const newAliasRestored = await aliasCold.display({ sessionId: sessionAlias, text: tokenAliasNew });
  assert.deepEqual(newAliasRestored, { replacements: [{ token: tokenAliasNew, text: phoneAlias }] });
  await host.waitFor(() => host.setAcks > aliasAckBefore, 'alias snapshot acknowledgement');
  const aliasEntries = entriesFor(readStoredValue(), sessionAlias);
  const aliasTokens = new Set(aliasEntries.map((entry) => entry[2]));
  assert.ok(aliasTokens.has(tokenAliasOld), 'snapshot must keep the old token alias');
  assert.ok(aliasTokens.has(tokenAliasNew), 'snapshot must keep the new token alias');
  await aliasCold.stop();
  console.log('ok 12: a cold-start mask keeps both token aliases in the snapshot');

  host.getDelayMs = 0;
  const aliasReplay = new PluginProcess(host);
  assert.deepEqual(
    await aliasReplay.display({ sessionId: sessionAlias, text: tokenAliasOld }),
    { replacements: [{ token: tokenAliasOld, text: phoneAlias }] }
  );
  assert.deepEqual(
    await aliasReplay.display({ sessionId: sessionAlias, text: tokenAliasNew }),
    { replacements: [{ token: tokenAliasNew, text: phoneAlias }] }
  );
  assert.deepEqual(
    await aliasReplay.display({ sessionId: sessionA, text: tokenA }),
    { replacements: [{ token: tokenA, text: phoneA }] }
  );
  await aliasReplay.stop();
  console.log('ok 13: token aliases and earlier sessions still restore after another restart');

  // 保存失败：仍然返回脱敏正文，本次进程可还原，但重启后不能凭空恢复。
  host.failWrites = true;
  const process3 = new PluginProcess(host);
  const failedBefore = readStoreRaw();
  const failedAttempts = host.writeAttempts;
  const maskedFailed = await process3.mask({
    sessionId: sessionFailed,
    body: bodyWith(`call ${phoneFailed}`)
  });
  const tokenFailed = tokenFrom(maskedFailed);
  allTokens.push(tokenFailed);
  const failedDisplay = await process3.display({ sessionId: sessionFailed, text: tokenFailed });
  assert.deepEqual(failedDisplay, { replacements: [{ token: tokenFailed, text: phoneFailed }] });
  await host.waitFor(() => host.writeAttempts > failedAttempts, 'failed secret write attempt');
  await delay(100);
  assert.equal(readStoreRaw(), failedBefore, 'failed write must not replace the snapshot');
  const failedStore = snapshotOf(readStoredValue());
  assert.ok(!failedStore.entries.some((entry) => entry[0] === sessionFailed));
  console.log('ok 14: failed save keeps masking and in-process restore without touching storage');
  await process3.stop();

  host.failWrites = false;
  const process4 = new PluginProcess(host);
  const failedAfterRestart = await process4.display({ sessionId: sessionFailed, text: tokenFailed });
  assert.deepEqual(failedAfterRestart, {}, 'unpersisted mapping must not restore after restart');
  const stillRestored = await process4.display({ sessionId: sessionA, text: tokenA });
  assert.deepEqual(stillRestored, { replacements: [{ token: tokenA, text: phoneA }] });
  console.log('ok 15: failed writes do not poison or erase earlier persisted sessions');
  await process4.stop();

  const finalValue = readStoredValue();
  assertOwnStoredTokens(finalValue, 'final snapshot');
  const finalRaw = readStoreRaw();
  assertNoSensitive(
    finalRaw,
    [phoneA, phoneAux, phoneB, phoneFailed, phoneForeign, phoneAlias, ...allTokens, tokenFailed, 'AICODE_REDACT'],
    'final encrypted store file'
  );
  assert.ok(!finalValue.includes(foreignToken), 'foreign plugin token must not be persisted');
  assert.ok(!finalValue.includes(otherToken), 'other plugin token must never enter this snapshot');
  assert.ok(!finalValue.includes(evilToken), 'evil plugin token must never enter this snapshot');
  console.log('ok 16: no plaintext or foreign-plugin token in the simulated encrypted storage');
}

main()
  .then(() => {
    fs.rmSync(tmpDir, { recursive: true, force: true });
    console.log('all chat-display persistence checks passed');
  })
  .catch((error) => {
    for (const process of activeProcesses) process.child.kill('SIGKILL');
    fs.rmSync(tmpDir, { recursive: true, force: true });
    console.error(error && error.stack ? error.stack : error);
    process.exitCode = 1;
  });