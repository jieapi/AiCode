import { randomBytes } from 'crypto';
import { definePlugin, hostCall, type PluginArgs, type PluginHandler } from '@jieapi/plugin-sdk';

const PLUGIN_ID = 'jieapi.chat-display-demo';
const PLUGIN_ID_PATTERN = PLUGIN_ID.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
const PHONE = /(?<![0-9])(?:\+86[ -]?)?1[3-9][0-9][ -]?[0-9]{4}[ -]?[0-9]{4}(?![0-9])/g;
const PHONE_FULL = /^(?:\+86[ -]?)?1[3-9][0-9][ -]?[0-9]{4}[ -]?[0-9]{4}$/;
const ANY_REDACT_TOKEN_BODY = '\\{\\{AICODE_REDACT:[^:{}]{1,128}:[A-Za-z0-9_-]{1,64}\\}\\}';
const ANY_REDACT_TOKEN_FULL = new RegExp(`^${ANY_REDACT_TOKEN_BODY}$`);
const REDACT_TOKEN_BODY = `\\{\\{AICODE_REDACT:${PLUGIN_ID_PATTERN}:[A-Za-z0-9_-]{1,64}\\}\\}`;
const REDACT_TOKEN = new RegExp(REDACT_TOKEN_BODY, 'g');
const REDACT_TOKEN_FULL = new RegExp(`^${REDACT_TOKEN_BODY}$`);
const HAS_OWN_TOKEN = new RegExp(REDACT_TOKEN_BODY);
const TOKEN_OR_PHONE = new RegExp(`${ANY_REDACT_TOKEN_BODY}|${PHONE.source}`, 'g');
const SESSION_ID = /^[^\u0000-\u001f\u007f]{1,64}$/;

const SECRET_KEY = 'phone-map';
const SNAPSHOT_VERSION = 1;
const MAX_SESSIONS = 32;
const MAX_TOKENS_PER_SESSION = 32;
const MAX_TOKENS_TOTAL = 256;
const MAX_SNAPSHOT_BYTES = 60 * 1024;

interface Replacement {
  token: string;
  text: string;
}

interface DisplayResult {
  replacements: Replacement[];
}

/** token -> phone；按插入顺序保存，用于按会话还原。 */
type PhoneMap = Map<string, string>;
type SnapshotEntry = [sessionId: string, phone: string, token: string];
const sessions = new Map<string, PhoneMap>();

let loaded = false;
let loading: Promise<void> | null = null;
let persistQueued = false;
let persistRunning = false;

/** 同一号码复用已有的本插件 token，避免重复生成。 */
function latestRedactTokenFor(map: PhoneMap, phone: string): string | undefined {
  let latest: string | undefined;
  for (const [token, owner] of map) {
    if (owner === phone && REDACT_TOKEN_FULL.test(token)) latest = token;
  }
  return latest;
}

function trimSession(map: PhoneMap): void {
  while (map.size > MAX_TOKENS_PER_SESSION) {
    const oldest = map.keys().next().value;
    if (oldest === undefined) return;
    map.delete(oldest);
  }
}

function evictOldestToken(): boolean {
  for (const [sessionId, map] of sessions) {
    const token = map.keys().next().value;
    if (token === undefined) {
      sessions.delete(sessionId);
      continue;
    }
    map.delete(token);
    if (map.size === 0) sessions.delete(sessionId);
    return true;
  }
  return false;
}

function trimToLimits(): void {
  while (sessions.size > MAX_SESSIONS) {
    const oldest = sessions.keys().next().value;
    if (oldest === undefined) break;
    sessions.delete(oldest);
  }
  let total = 0;
  for (const map of sessions.values()) {
    trimSession(map);
    total += map.size;
  }
  while (total > MAX_TOKENS_TOTAL && evictOldestToken()) total -= 1;
}

function getSessionMap(sessionId: string): PhoneMap {
  let map = sessions.get(sessionId);
  if (map) {
    sessions.delete(sessionId);
  } else {
    map = new Map<string, string>();
  }
  sessions.set(sessionId, map);
  trimToLimits();
  return map;
}

function findSessionMap(sessionId: string): PhoneMap | undefined {
  const map = sessions.get(sessionId);
  if (!map) return undefined;
  sessions.delete(sessionId);
  sessions.set(sessionId, map);
  return map;
}

function maskPhone(map: PhoneMap, phone: string): string {
  const existing = latestRedactTokenFor(map, phone);
  if (existing !== undefined) {
    map.delete(existing);
    map.set(existing, phone);
    return existing;
  }
  let token: string;
  do {
    token = `{{AICODE_REDACT:${PLUGIN_ID}:${randomBytes(16).toString('hex')}}}`;
  } while (map.has(token));
  map.set(token, phone);
  trimSession(map);
  return token;
}

function isStorableSession(sessionId: unknown): sessionId is string {
  return typeof sessionId === 'string' && SESSION_ID.test(sessionId);
}

function snapshotEntries(): SnapshotEntry[] {
  const entries: SnapshotEntry[] = [];
  for (const [sessionId, map] of sessions) {
    if (!isStorableSession(sessionId)) continue;
    for (const [token, phone] of map) {
      if (PHONE_FULL.test(phone) && REDACT_TOKEN_FULL.test(token)) entries.push([sessionId, phone, token]);
    }
  }
  return entries;
}

function serializeSnapshot(): string {
  trimToLimits();
  for (;;) {
    const value = JSON.stringify({ v: SNAPSHOT_VERSION, entries: snapshotEntries() });
    if (Buffer.byteLength(value, 'utf8') <= MAX_SNAPSHOT_BYTES) return value;
    if (!evictOldestToken()) return JSON.stringify({ v: SNAPSHOT_VERSION, entries: [] });
  }
}

function mergeSnapshot(raw: string): void {
  let parsed: unknown;
  try {
    parsed = JSON.parse(raw);
  } catch {
    return;
  }
  if (typeof parsed !== 'object' || parsed === null) return;
  const snapshot = parsed as { v?: unknown; entries?: unknown };
  if (snapshot.v !== SNAPSHOT_VERSION || !Array.isArray(snapshot.entries)) return;

  const loadedGroups = new Map<string, Array<[token: string, phone: string]>>();
  for (const item of snapshot.entries.slice(-MAX_TOKENS_TOTAL)) {
    if (!Array.isArray(item) || item.length !== 3) continue;
    const [sessionId, phone, token] = item;
    if (!isStorableSession(sessionId)) continue;
    if (typeof phone !== 'string' || !PHONE_FULL.test(phone)) continue;
    if (typeof token !== 'string' || !REDACT_TOKEN_FULL.test(token)) continue;
    let group = loadedGroups.get(sessionId);
    if (!group) {
      group = [];
      loadedGroups.set(sessionId, group);
    }
    group.push([token, phone]);
  }

  const localOrder = Array.from(sessions);
  const loadedIds: string[] = [];
  for (const [sessionId, group] of loadedGroups) {
    const existing = sessions.get(sessionId);
    let map = existing;
    if (!map) {
      map = new Map<string, string>();
      loadedIds.push(sessionId);
    }
    const merged = new Map<string, string>();
    for (const [token, phone] of group) {
      if (!map.has(token) && !merged.has(token)) merged.set(token, phone);
    }
    for (const [token, phone] of map) merged.set(token, phone);
    if (existing) {
      existing.clear();
      for (const [token, phone] of merged) existing.set(token, phone);
    } else {
      map = merged;
    }
    sessions.set(sessionId, map);
  }

  if (loadedIds.length > 0) {
    const ordered = new Map<string, PhoneMap>();
    for (const sessionId of loadedIds) {
      const map = sessions.get(sessionId);
      if (map) ordered.set(sessionId, map);
    }
    for (const [sessionId, map] of localOrder) ordered.set(sessionId, map);
    for (const [sessionId, map] of sessions) {
      if (!ordered.has(sessionId)) ordered.set(sessionId, map);
    }
    sessions.clear();
    for (const [sessionId, map] of ordered) sessions.set(sessionId, map);
  }
  trimToLimits();
}

function ensureLoaded(): Promise<void> {
  if (loaded) return Promise.resolve();
  if (loading) return loading;
  loading = (async () => {
    try {
      const result = await hostCall('host.secrets.get', { key: SECRET_KEY });
      if (typeof result.value === 'string' && result.value) mergeSnapshot(result.value);
    } catch {
      // 读取失败时保留本次进程内的映射，不把任何值写入日志。
    } finally {
      loaded = true;
      loading = null;
    }
  })();
  return loading;
}

async function persistLoop(): Promise<void> {
  try {
    await ensureLoaded();
    while (persistQueued) {
      persistQueued = false;
      try {
        await hostCall('host.secrets.set', { key: SECRET_KEY, value: serializeSnapshot() });
      } catch {
        // 保存失败时只保留内存映射，下一次脱敏会再次尝试。
      }
    }
  } finally {
    persistRunning = false;
    if (persistQueued) {
      persistRunning = true;
      void persistLoop();
    }
  }
}

function schedulePersist(): void {
  persistQueued = true;
  if (persistRunning) return;
  persistRunning = true;
  void persistLoop();
}

const handlers = {
  'hooks.maskPhone': (args: PluginArgs): { body?: string } => {
    if (typeof args.body !== 'string') return {};
    const sessionId =
      typeof args.sessionId === 'string' && args.sessionId.trim() ? args.sessionId : undefined;
    let map: PhoneMap | undefined;
    const body = JSON.parse(args.body, (_key, value: unknown) => {
      if (typeof value !== 'string') return value;
      return value.replace(TOKEN_OR_PHONE, (match) => {
        if (ANY_REDACT_TOKEN_FULL.test(match)) return match;
        const target = (map ??= sessionId ? getSessionMap(sessionId) : new Map<string, string>());
        return maskPhone(target, match);
      });
    });
    if (map && sessionId) {
      trimToLimits();
      schedulePersist();
    }
    return map ? { body: JSON.stringify(body) } : {};
  },
  'hooks.onDisplay': async (args: PluginArgs): Promise<DisplayResult | Record<string, never>> => {
    if (typeof args.sessionId !== 'string' || !args.sessionId.trim() || typeof args.text !== 'string') {
      return {};
    }
    if (!HAS_OWN_TOKEN.test(args.text)) return {};
    await ensureLoaded();
    const map = findSessionMap(args.sessionId);
    if (!map) return {};

    const replacements: Replacement[] = [];
    for (const token of new Set(args.text.match(REDACT_TOKEN) ?? [])) {
      const phone = map.get(token);
      if (phone !== undefined) replacements.push({ token, text: phone });
    }
    return replacements.length === 0 ? {} : { replacements };
  }
} satisfies Record<string, PluginHandler>;

definePlugin({ handlers });