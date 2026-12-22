import {
  Card,
  definePlugin,
  hostCall,
  type CardNode,
  type DashboardArgs,
  type DashboardCard,
  type PluginArgs,
  type PluginHandler,
  type ToolBeforeHookResult
} from '@jieapi/plugin-sdk';

// ───────────────────────── 待办面板（输入框上方） ─────────────────────────

type TodoStatus = 'pending' | 'in_progress' | 'completed';

interface TodoItem {
  subject: string;
  description: string;
  status: TodoStatus;
}

// 按会话归档的待办，持久化在插件数据目录（data://），重启 App 后恢复；卸载时随插件清理。
const STORE_PATH = 'data://todos.json';
const todosBySession = new Map<string, TodoItem[]>();
let loadPromise: Promise<void> | null = null;
let writeChain: Promise<unknown> = Promise.resolve();

/** 首次用到时读一次存档；文件不存在（首次运行）视为空。 */
function ensureLoaded(): Promise<void> {
  loadPromise ??= (async () => {
    try {
      const file = await hostCall<{ content?: string }>('host.fs.read', { path: STORE_PATH });
      const stored = JSON.parse(file.content ?? '{}') as Record<string, unknown>;
      for (const [sessionId, items] of Object.entries(stored)) {
        todosBySession.set(sessionId, readTodos(items));
      }
    } catch {
      // 没有存档时保持空列表
    }
  })();
  return loadPromise;
}

/** 串行落盘，避免并发写入乱序；失败只影响持久化，不影响当前展示。 */
function persist(): void {
  const snapshot = JSON.stringify(Object.fromEntries(todosBySession));
  writeChain = writeChain
    .then(() => hostCall('host.fs.write', { path: STORE_PATH, content: snapshot }))
    .catch(() => undefined);
}

function todosOf(sessionId: string | undefined): TodoItem[] {
  return (sessionId ? todosBySession.get(sessionId) : undefined) ?? [];
}

function isStatus(value: unknown): value is TodoStatus {
  return value === 'pending' || value === 'in_progress' || value === 'completed';
}

/** todo 工具的参数是 `items`：每项为 `{subject, description?, status?, priority?}`，也允许纯字符串；整体替换当前列表。 */
function readTodos(raw: unknown): TodoItem[] {
  if (!Array.isArray(raw)) return [];
  return raw.flatMap((item): TodoItem[] => {
    if (typeof item === 'string') {
      const subject = item.trim();
      return subject ? [{ subject, description: '', status: 'pending' }] : [];
    }
    if (!item || typeof item !== 'object') return [];
    const { subject, description, status } = item as { subject?: unknown; description?: unknown; status?: unknown };
    const text = String(subject ?? '').trim();
    if (!text) return [];
    return [{ subject: text, description: String(description ?? '').trim(), status: isStatus(status) ? status : 'pending' }];
  });
}

/** 与内置待办一致的状态图标：完成为绿勾，进行中为 8dp 实心点，待办为空心圈，都占 16dp 位置。 */
function statusIcon(item: TodoItem): CardNode {
  if (item.status === 'completed') return Card.icon('check', { size: 16, color: 'Good' });
  if (item.status === 'in_progress') return Card.container([Card.dot('Accent', 8)], { padding: 4 });
  return Card.icon('circle', { size: 16, color: 'Subtle' });
}

function todoCard(todos: TodoItem[]): DashboardCard {
  const doneCount = todos.filter((item) => item.status === 'completed').length;
  const inProgress = todos.find((item) => item.status === 'in_progress');

  const rows: CardNode[] = todos.map((item) => {
    const completed = item.status === 'completed';
    const title = Card.row(
      [
        statusIcon(item),
        Card.text(item.subject, { size: 12, flex: 1, maxLines: 2, subtle: completed, strike: completed }),
        ...(item.status === 'in_progress' ? [Card.badge('进行中', 'Accent', { size: 11, border: false })] : [])
      ],
      { gap: 8 }
    );
    // 描述与标题左对齐到图标之后（16dp 图标 + 8dp 间距），已完成项不显示描述。
    if (!item.description || completed) return title;
    return Card.column(
      [title, Card.text(item.description, { size: 12, subtle: true, maxLines: 2, padding: { left: 24 } })],
      { gap: 2 }
    );
  });

  const body: CardNode[] = [
    Card.column(rows.length > 0 ? rows : [Card.text('还没有待办：让 AI 用 todo 工具规划任务', { size: 12, subtle: true })], { gap: 4 })
  ];

  // 顶行（收起态）在展开后仍然显示，充当标题行。
  const compact = Card.row(
    [
      Card.icon('check-square', { size: 15, color: 'Accent' }),
      Card.text('待办', { size: 13, fontWeight: 'Bolder' }),
      Card.badge(
        todos.length === 0 ? '暂无待办' : doneCount === todos.length ? '全部完成' : `${doneCount}/${todos.length} 完成`,
        'Subtle',
        { size: 11, border: false }
      ),
      ...(inProgress ? [Card.text(inProgress.subject, { size: 12, subtle: true, flex: 1, maxLines: 1 })] : [Card.fill()])
    ],
    { gap: 6 }
  );
  return Card.build(body, { compact, gap: 4 });
}

/** `agent.tool.before`：只读 todo 工具的参数，按会话归档并落盘；不改写也不拦截，其他工具原样放行。 */
const syncTodo = (async (raw: PluginArgs): Promise<ToolBeforeHookResult> => {
  const args = raw as { sessionId?: unknown; toolName?: unknown; arguments?: { items?: unknown } };
  const sessionId = String(args.sessionId ?? '');
  if (!sessionId || args.toolName !== 'todo') return {};
  await ensureLoaded();
  todosBySession.set(sessionId, readTodos(args.arguments?.items));
  persist();
  return {};
}) satisfies PluginHandler;

/** `contributes.dashboards` 的 handler：只渲染当前会话的待办；没有待办时返回 null，面板本次不显示。 */
const renderTodo = (async (raw: PluginArgs): Promise<DashboardCard | null> => {
  await ensureLoaded();
  const args = raw as unknown as DashboardArgs;
  const items = todosOf(args.context?.sessionId);
  return items.length > 0 ? todoCard(items) : null;
}) satisfies PluginHandler;

// ───────────────────────── 用量详情（工具栏弹层） ─────────────────────────

interface UsageContext {
  totalInputTokens?: unknown;
  totalCachedTokens?: unknown;
  totalOutputTokens?: unknown;
  contextUsedTokens?: unknown;
  contextLimitTokens?: unknown;
  callCount?: unknown;
  modelDurationMillis?: unknown;
  avgTtfbMillis?: unknown;
  outputTokensPerSecond?: unknown;
  userTurnCount?: unknown;
}

interface Usage {
  input: number;
  cached: number;
  output: number;
  contextUsed: number;
  contextLimit: number;
  calls: number;
  turns: number;
  durationMs: number;
  ttfbMs: number;
  tps: number;
}

function num(value: unknown): number {
  const n = Number(value);
  return Number.isFinite(n) ? n : 0;
}

/** 会话还没有调用记录时各项都是 0，不填充示例数字。 */
function usageOf(raw: UsageContext | undefined): Usage {
  const ctx = raw ?? {};
  return {
    input: num(ctx.totalInputTokens),
    cached: num(ctx.totalCachedTokens),
    output: num(ctx.totalOutputTokens),
    contextUsed: num(ctx.contextUsedTokens),
    contextLimit: num(ctx.contextLimitTokens),
    calls: Math.round(num(ctx.callCount)),
    turns: Math.round(num(ctx.userTurnCount)),
    durationMs: num(ctx.modelDurationMillis),
    ttfbMs: num(ctx.avgTtfbMillis),
    tps: num(ctx.outputTokensPerSecond)
  };
}

function fmtInt(n: number): string {
  return Math.round(n).toLocaleString('en-US');
}

function fmtSec(ms: number): string {
  return `${(ms / 1000).toFixed(1)}s`;
}

function percent(part: number, whole: number): number | null {
  return whole > 0 ? Math.min(100, (part / whole) * 100) : null;
}

/** 图标 + 标题 + 副标题 + 右侧大数字。 */
function usageHeader(u: Usage): CardNode {
  const badge = Card.container([Card.icon('database', { size: 18, color: 'Accent' })], {
    style: 'Accent',
    radius: 14,
    padding: 5,
    border: false
  });
  return Card.row(
    [
      badge,
      Card.column([Card.text('Token 用量', { size: 18, fontWeight: 'Bolder' }), Card.text('本会话累计', { size: 12, subtle: true })], {
        flex: 1,
        gap: 2
      }),
      Card.text(fmtInt(u.input + u.output), { size: 28, fontWeight: 'Bolder' })
    ],
    { gap: 10 }
  );
}

/** 分组卡片：图标 + 标题 + 右侧摘要，下面是分隔线与任意内容。 */
function group(icon: string, title: string, trailing: string, ...items: CardNode[]): CardNode {
  return Card.container(
    [
      Card.row(
        [
          Card.icon(icon, { size: 14, color: 'Subtle' }),
          Card.text(title, { size: 14, subtle: true, flex: 1 }),
          Card.text(trailing, { size: 14, fontWeight: 'Bolder' })
        ],
        { gap: 6 }
      ),
      Card.divider('None'),
      ...items
    ],
    { style: 'Emphasis', radius: 12, padding: 12, gap: 8, border: false }
  );
}

function usageCard(raw: UsageContext | undefined): DashboardCard {
  const u = usageOf(raw);
  const ctxPct = percent(u.contextUsed, u.contextLimit);
  const cachePct = percent(u.cached, u.input);
  const body: CardNode[] = [
    usageHeader(u),
    group(
      'clock',
      '上下文用量',
      ctxPct === null ? fmtInt(u.contextUsed) : `${fmtInt(u.contextUsed)} / ${fmtInt(u.contextLimit)} · ${ctxPct.toFixed(0)}%`,
      Card.progress(ctxPct ?? 0, { color: 'Good', height: 6 })
    ),
    group(
      'database',
      '缓存',
      cachePct === null ? '-' : `${cachePct.toFixed(1)}%`,
      Card.progress(cachePct ?? 0, { color: 'Accent', height: 6 }),
      Card.facts([
        ['未缓存输入', fmtInt(Math.max(0, u.input - u.cached))],
        ['缓存读取', fmtInt(u.cached)],
        ['输出', fmtInt(u.output)]
      ], { size: 13 })
    ),
    group(
      'bar-chart',
      '会话统计',
      `${u.turns} 轮 ${u.calls} 步`,
      Card.facts([
        ['调用次数', String(u.calls)],
        ['模型用时', fmtSec(u.durationMs)],
        ['首 token 平均（TTFT）', fmtSec(u.ttfbMs)],
        ['输出速度（TPS）', `${fmtInt(u.tps)} tok/s`]
      ], { size: 13 })
    ),
    Card.row([Card.fill(), Card.button('记一次快照', { action: 'submit', id: 'snapshot', style: 'Accent' })], { gap: 8 }),
    Card.text(snapshots > 0 ? `已记 ${snapshots} 次快照，最近一次：${lastSnapshot}` : '', {
      size: 12,
      subtle: true,
      visible: snapshots > 0
    })
  ];
  return Card.build(body, { gap: 10 });
}

let snapshots = 0;
let lastSnapshot = '';

function snapshot(u: Usage): void {
  snapshots += 1;
  lastSnapshot = `${u.calls} 次调用，累计 ${fmtInt(u.input + u.output)} tokens`;
}

/** `chat.input.toolbar` 入口：首次点击渲染用量详情，卡片内 submit 带 `kind=action` 再次进入同一 handler。 */
const openTool = ((raw: PluginArgs): DashboardCard => {
  const args = raw as PluginArgs & { kind?: unknown; action?: { id?: unknown }; context?: unknown };
  const ctx = args.context as UsageContext | undefined;
  if (args.kind === 'action' && String(args.action?.id) === 'snapshot') snapshot(usageOf(ctx));
  return usageCard(ctx);
}) satisfies PluginHandler;

const handlers = {
  'todo.sync': syncTodo,
  'todo.render': renderTodo,
  'dashboard.tool': openTool
} satisfies Record<string, PluginHandler>;

definePlugin({ handlers });
